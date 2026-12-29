// cc -std=c11 -Wall -Wextra -Werror -Iwatch/test -Iwatch watch/test/test_health_bridge.c -o /tmp/t && /tmp/t
// With a file name as argument, the bytes that were sent are written there for the Kotlin test.
#include "../health_bridge.c"
#include <assert.h>
#include <stdio.h>
#include <string.h>

static bool connected, create_fails, persist_fails;
static uint8_t sent[4096], stored[256];
static size_t sent_len, stored_len;
static int sessions;

DataLoggingSessionRef data_logging_create(uint32_t tag, DataLoggingItemType type, uint16_t length, bool resume) {
  assert(tag == 0x48425247 && type == DATA_LOGGING_BYTE_ARRAY && length == 24 && !resume);
  if (create_fails) return NULL;
  sessions++;
  return &sessions;
}
void data_logging_finish(DataLoggingSessionRef s) { assert(s); }
DataLoggingResult data_logging_log(DataLoggingSessionRef s, const void *data, uint32_t n) {
  assert(s && n > 0 && n <= 10);
  memcpy(sent + sent_len, data, n * 24);
  sent_len += n * 24;
  return DATA_LOGGING_SUCCESS;
}
// Key 7: waiting entries. Key 8: received entries.
static uint8_t seen[8];
static size_t seen_len;
bool persist_exists(const uint32_t key) { return key == 8 ? seen_len > 0 : stored_len > 0; }
int persist_read_data(const uint32_t key, void *b, const size_t size) {
  if (key == 8) { if (!seen_len) return -1; memcpy(b, seen, seen_len); return (int)seen_len; }
  assert(key == 7 && size >= stored_len); memcpy(b, stored, stored_len); return (int)stored_len;
}
int persist_write_data(const uint32_t key, const void *d, const size_t size) {
  if (key == 8) { assert(size == 8); memcpy(seen, d, 8); seen_len = 8; return 8; }
  assert(key == 7); if (persist_fails) return -1;
  assert(size <= 256); memcpy(stored, d, size); stored_len = size; return (int)size;
}
int persist_delete(const uint32_t key) { assert(key == 7); stored_len = 0; return 0; }

// AppMessage: one inbox message and one outbox message at a time; timers run when asked.
struct DictionaryIterator { int unused; };
static DictionaryIterator dict;
static Tuple in_tuple;
static uint8_t in_data[300];
static bool outbox_busy, outbox_open;
static uint8_t out_sub[64], out_ack[8];
static int out_sub_len = -1, out_ack_len = -1, sends;
Tuple *dict_find(const DictionaryIterator *iter, const uint32_t key) {
  (void)iter; return key == in_tuple.key ? &in_tuple : NULL;
}
int dict_write_data(DictionaryIterator *iter, const uint32_t key, const uint8_t *data, const uint16_t size) {
  assert(iter == &dict && outbox_open);
  if (key == 0x48425253) { memcpy(out_sub, data, size); out_sub_len = size; }
  else { assert(key == 0x48425241 && size == 8); memcpy(out_ack, data, size); out_ack_len = size; }
  return 0;
}
AppMessageResult app_message_outbox_begin(DictionaryIterator **iter) {
  if (outbox_busy) return APP_MSG_BUSY;
  out_sub_len = out_ack_len = -1; outbox_open = true; *iter = &dict; return APP_MSG_OK;
}
AppMessageResult app_message_outbox_send(void) { assert(outbox_open); outbox_open = false; sends++; return APP_MSG_OK; }
#define MAX_TIMERS 8
static struct { AppTimerCallback cb; uint32_t ms; } timers[MAX_TIMERS];
static int timer_count;
AppTimer *app_timer_register(uint32_t ms, AppTimerCallback cb, void *data) {
  (void)data; assert(timer_count < MAX_TIMERS);
  timers[timer_count].cb = cb; timers[timer_count].ms = ms; timer_count++;
  return (AppTimer *)&timers[timer_count - 1];
}
static void run_timers(void) {  // runs the timers that exist now, oldest first
  int n = timer_count; AppTimerCallback cbs[MAX_TIMERS];
  for (int i = 0; i < n; i++) cbs[i] = timers[i].cb;
  timer_count = 0;
  for (int i = 0; i < n; i++) cbs[i](NULL);
}

static int received, received_sub, received_ml;
static void on_entry(const HealthBridgeEntry *e, bool subtract, void *ctx) {
  assert(ctx == &received && e->type == HB_HYDRATION && e->end == 1800000000);
  received++; if (subtract) received_sub++;
  received_ml += subtract ? -e->value : e->value;
}
// Phone → watch: list id, then items numbered from `first`.
static bool deliver(uint32_t list, uint32_t first, int n, bool subtract_last) {
  in_tuple.key = 0x48425245; in_tuple.length = 4 + 24 * n; in_tuple.value = (TupleValue *)in_data;
  memcpy(in_data, &list, 4);
  for (int i = 0; i < n; i++) {
    uint32_t number = first + i;
    HbItem it = { .version = 1, .op_flags = (subtract_last && i == n - 1) ? HB_OP_SUB : HB_OP_ADD,
                  .type = 1, .end = 1800000000u, .value = 100, .nonce = number & 0xFFFF,
                  .counter = number >> 16 };
    memcpy(in_data + 4 + 24 * i, &it, 24);
  }
  return health_bridge_inbox(&dict);
}
static uint32_t acked(void) { assert(out_ack_len == 8); uint32_t v; memcpy(&v, out_ack + 4, 4); return v; }

static void test_receiving(void) {
  in_tuple.key = 1;  // someone else's message
  assert(!health_bridge_inbox(&dict));

  outbox_busy = true;  // the subscription waits for a free outbox
  HealthBridgeType types[] = { HB_HYDRATION, HB_CAFFEINE };
  health_bridge_subscribe(types, 2, 8, on_entry, &received);
  run_timers();
  assert(sends == 0 && timer_count == 1);
  outbox_busy = false;
  run_timers();
  assert(sends == 1 && out_sub_len == 5 && out_sub[0] == 1 && out_sub[1] == 1 && out_sub[3] == 2);

  assert(deliver(0xABCD, 1, 3, false) && received == 3 && received_ml == 300);
  run_timers();  // the retry timer sees the answer and stays quiet; the ack goes out
  assert(sends == 2 && out_sub_len == -1 && acked() == 3);

  assert(deliver(0xABCD, 2, 3, true) && received == 4 && received_sub == 1 && received_ml == 200);
  run_timers();
  assert(acked() == 4);  // 2 and 3 were repeats

  // After a restart, already received entries stay received.
  health_bridge_subscribe(types, 2, 8, on_entry, &received);
  run_timers();
  assert(deliver(0xABCD, 1, 4, false) && received == 4);
  run_timers();
  assert(acked() == 4);

  // The phone started a new list: numbering starts again.
  assert(deliver(0x1234, 1, 1, false) && received == 5);
  run_timers();
  assert(acked() == 1);

  // An empty answer: nothing to acknowledge.
  int before = sends;
  assert(deliver(0x1234, 9, 0, false));
  run_timers();
  assert(sends == before && timer_count == 0);
}

bool connection_service_peek_pebble_app_connection(void) { return connected; }
uint16_t time_ms(time_t *t, uint16_t *ms) { (void)ms; *t = time(NULL); return 123; }

static void restart_app(void) { s_count = 0; s_persisted = false; s_ready = false; s_counter = 0; health_bridge_init(7); }

int main(int argc, char **argv) {
  assert(!health_bridge_add(HB_HYDRATION, 250));  // init is missing

  connected = true;
  restart_app();
  assert(health_bridge_add(HB_HYDRATION, 250) && sent_len == 24 && sessions == 1 && stored_len == 0);
  assert(health_bridge_subtract(HB_HYDRATION, 50) && sent_len == 48);

  connected = false;  // offline: kept across an app restart, sent on the next start
  assert(health_bridge_add(HB_HYDRATION, 300) && sent_len == 48 && stored_len == 24);
  restart_app();
  assert(s_count == 1 && health_bridge_add(HB_HYDRATION, 200) && stored_len == 48);
  connected = true;
  restart_app();
  assert(sent_len == 96 && sessions == 3 && stored_len == 0 && s_count == 0);
  size_t sample_len = sent_len;

  connected = false;  // 25 offline entries use two sessions, five stay in storage
  for (int i = 0; i < 25; i++) assert(health_bridge_add(HB_HYDRATION, 100 + i));
  assert(sessions == 5 && stored_len == 5 * 24);
  health_bridge_flush();
  assert(sessions == 5);

  create_fails = true;  // nowhere left to go: report it, keep the older entries
  for (int i = 0; i < 5; i++) assert(health_bridge_add(HB_HYDRATION, 1));
  assert(!health_bridge_add(HB_HYDRATION, 1) && stored_len == 240);
  create_fails = false;
  connected = true;
  health_bridge_flush();
  assert(sent_len == sample_len + 30 * 24 && stored_len == 0);

  connected = false; persist_fails = true;  // storage full: falls back to a session
  assert(health_bridge_add(HB_HYDRATION, 1) && s_count == 0);

  connected = true; persist_fails = false;  // a correction for an earlier time keeps that time
  assert(health_bridge_subtract_at(HB_HYDRATION, 50, 1800000000));
  const HbItem *last = (const HbItem *)(sent + sent_len - 24);
  assert(last->op_flags == HB_OP_SUB && last->end == 1800000000u && last->value == 50);

  for (size_t a = 0; a < sent_len; a += 24)
    for (size_t b = a + 24; b < sent_len; b += 24) assert(memcmp(sent + a, sent + b, 24) != 0);

  test_receiving();

  if (argc > 1) {
    FILE *f = fopen(argv[1], "wb");
    assert(f && fwrite(sent, 1, sample_len, f) == sample_len);
    fclose(f);
  }
  puts("watch library: ok");
  return 0;
}
