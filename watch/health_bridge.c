// Health Bridge, watch side. Wire format: docs/PROTOCOL.md
// SPDX-License-Identifier: MIT
#include "health_bridge.h"
#include <string.h>

#define HB_TAG        0x48425247  // "HBRG"
#define HB_VERSION    1
#define HB_OP_ADD     0
#define HB_OP_SUB     1
#define HB_FLAG_AUTO  0x10
#define HB_MAX_ITEMS  10          // 240 bytes: fits one persist value and the data logging buffer

// AppMessage keys for receiving. All values are byte arrays, little endian.
#define HB_KEY_ENTRIES 0x48425245  // "HBRE" phone → watch: list id (4 bytes) + up to 10 items
#define HB_KEY_SUB     0x48425253  // "HBRS" watch → phone: version (1 byte) + types (2 bytes each)
#define HB_KEY_ACK     0x48425241  // "HBRA" watch → phone: list id + number of the last item
#define HB_MAX_TYPES   16

typedef struct __attribute__((__packed__)) {
  uint8_t  version;
  uint8_t  op_flags;
  uint16_t type;
  uint32_t end;
  uint32_t duration_s;
  int32_t  value;
  int32_t  value2;
  uint16_t nonce;    // nonce + counter make every item unique, so the phone can drop repeats
  uint16_t counter;
} HbItem;

_Static_assert(sizeof(HbItem) == 24, "HbItem must be 24 bytes");

static HbItem   s_items[HB_MAX_ITEMS];
static int      s_count;
static bool     s_persisted;  // storage holds entries that are still waiting
static bool     s_ready;
static uint32_t s_persist_key;
static uint16_t s_nonce;
static uint16_t s_counter;

// Hands all waiting items to the watch firmware, which stores them until the phone has them.
// data_logging_finish() makes the firmware send right away if the phone is connected.
static bool hand_over(void) {
  if (s_count == 0) return true;
  DataLoggingSessionRef session =
      data_logging_create(HB_TAG, DATA_LOGGING_BYTE_ARRAY, sizeof(HbItem), false);
  if (!session) return false;  // all sessions of the watch are in use
  DataLoggingResult result = data_logging_log(session, s_items, s_count);
  data_logging_finish(session);
  if (result != DATA_LOGGING_SUCCESS) return false;
  s_count = 0;
  if (s_persisted) {
    persist_delete(s_persist_key);
    s_persisted = false;
  }
  return true;
}

// The watch has only 20 logging sessions for all apps. Without a phone, entries are therefore
// collected here and handed over ten at a time.
static bool log_item(uint8_t op, const HealthBridgeEntry *e) {
  if (!s_ready) return false;
  if (s_count == HB_MAX_ITEMS && !hand_over()) return false;

  s_items[s_count++] = (HbItem){
    .version    = HB_VERSION,
    .op_flags   = op | (e->automatic ? HB_FLAG_AUTO : 0),
    .type       = e->type,
    .end        = (uint32_t)(e->end ? e->end : time(NULL)),
    .duration_s = e->duration_s,
    .value      = e->value,
    .value2     = e->value2,
    .nonce      = s_nonce,
    .counter    = s_counter++,
  };
  health_bridge_flush();
  if (s_count == 0) return true;

  int bytes = s_count * (int)sizeof(HbItem);
  if (persist_write_data(s_persist_key, s_items, bytes) == bytes) {
    s_persisted = true;
    return true;
  }
  return hand_over();  // storage full: use a logging session after all
}

void health_bridge_init(uint32_t persist_key) {
  time_t now;
  uint16_t ms = time_ms(&now, NULL);
  s_nonce       = (uint16_t)((uint32_t)now * 1000u + ms);
  s_persist_key = persist_key;
  s_ready       = true;
  if (persist_exists(persist_key)) {
    int bytes = persist_read_data(persist_key, s_items, sizeof(s_items));
    s_count     = bytes > 0 ? bytes / (int)sizeof(HbItem) : 0;
    s_persisted = true;
  }
  health_bridge_flush();
}

void health_bridge_flush(void) {
  if (s_count > 0 && connection_service_peek_pebble_app_connection()) hand_over();
}

bool health_bridge_log(const HealthBridgeEntry *entry) {
  return log_item(HB_OP_ADD, entry);
}

bool health_bridge_add(HealthBridgeType type, int32_t value) {
  return log_item(HB_OP_ADD, &(HealthBridgeEntry){ .type = type, .value = value });
}

bool health_bridge_subtract(HealthBridgeType type, int32_t value) {
  return health_bridge_subtract_at(type, value, 0);
}

bool health_bridge_subtract_at(HealthBridgeType type, int32_t value, time_t end) {
  return log_item(HB_OP_SUB, &(HealthBridgeEntry){ .type = type, .value = value, .end = end });
}

// --- Receiving ------------------------------------------------------------------------------
// The phone numbers every entry. In received items, nonce and counter hold that number
// (low and high half). The list id changes when the phone's list starts over, for example
// after Health Bridge was reinstalled.

typedef struct { uint32_t list; uint32_t last; } HbSeen;

static HealthBridgeReceiver s_receiver;
static void    *s_receiver_ctx;
static uint16_t s_types[HB_MAX_TYPES];
static uint8_t  s_type_count;
static uint32_t s_seen_key;
static HbSeen   s_seen;
static bool     s_want_sub, s_want_ack, s_answered;
static int      s_sub_tries;
static AppTimer *s_send_timer, *s_retry_timer;

static void send_now(void *data);

static void send_later(uint32_t ms) {
  if (!s_send_timer) s_send_timer = app_timer_register(ms, send_now, NULL);
}

static void put32(uint8_t *p, uint32_t v) {
  p[0] = v; p[1] = v >> 8; p[2] = v >> 16; p[3] = v >> 24;
}

static uint32_t get32(const uint8_t *p) {
  return p[0] | (uint32_t)p[1] << 8 | (uint32_t)p[2] << 16 | (uint32_t)p[3] << 24;
}

// The phone answers every subscription, even with no entries. Without an answer, try again.
static void retry_subscribe(void *data) {
  (void)data;
  s_retry_timer = NULL;
  if (s_answered || s_sub_tries >= 3) return;
  s_want_sub = true;
  send_later(0);
}

// The outbox may be busy with your own messages. Then this simply tries again a bit later.
static void send_now(void *data) {
  (void)data;
  s_send_timer = NULL;
  if (!s_want_sub && !s_want_ack) return;
  DictionaryIterator *iter;
  if (app_message_outbox_begin(&iter) != APP_MSG_OK) {
    send_later(500);
    return;
  }
  if (s_want_sub) {
    uint8_t sub[1 + 2 * HB_MAX_TYPES];
    sub[0] = HB_VERSION;
    for (int i = 0; i < s_type_count; i++) {
      sub[1 + 2 * i] = s_types[i];
      sub[2 + 2 * i] = s_types[i] >> 8;
    }
    dict_write_data(iter, HB_KEY_SUB, sub, 1 + 2 * s_type_count);
  }
  if (s_want_ack) {
    uint8_t ack[8];
    put32(ack, s_seen.list);
    put32(ack + 4, s_seen.last);
    dict_write_data(iter, HB_KEY_ACK, ack, sizeof(ack));
  }
  if (app_message_outbox_send() != APP_MSG_OK) {
    send_later(500);
    return;
  }
  if (s_want_sub) {
    s_sub_tries++;
    if (!s_retry_timer) s_retry_timer = app_timer_register(5000, retry_subscribe, NULL);
  }
  s_want_sub = s_want_ack = false;
}

void health_bridge_subscribe(const HealthBridgeType *types, uint8_t count, uint32_t seen_key,
                             HealthBridgeReceiver receiver, void *context) {
  if (count > HB_MAX_TYPES) count = HB_MAX_TYPES;
  for (int i = 0; i < count; i++) s_types[i] = (uint16_t)types[i];
  s_type_count   = count;
  s_receiver     = receiver;
  s_receiver_ctx = context;
  s_seen_key     = seen_key;
  s_seen         = (HbSeen){ 0, 0 };
  if (persist_read_data(seen_key, &s_seen, sizeof(s_seen)) != (int)sizeof(s_seen)) {
    s_seen = (HbSeen){ 0, 0 };
  }
  s_answered  = false;
  s_sub_tries = 0;
  s_want_sub  = true;
  send_later(0);
}

bool health_bridge_inbox(DictionaryIterator *iter) {
  Tuple *t = dict_find(iter, HB_KEY_ENTRIES);
  if (!t) return false;
  s_answered = true;
  if (t->length < 4) return true;
  const uint8_t *data = t->value->data;
  uint32_t list = get32(data);
  if (list != s_seen.list) s_seen = (HbSeen){ list, 0 };  // the phone started a new list
  int n = (t->length - 4) / (int)sizeof(HbItem);
  for (int i = 0; i < n; i++) {
    HbItem item;
    memcpy(&item, data + 4 + i * sizeof(HbItem), sizeof(HbItem));
    uint32_t number = item.nonce | (uint32_t)item.counter << 16;
    if (item.version != HB_VERSION || number <= s_seen.last) continue;
    s_seen.last = number;
    if (!s_receiver) continue;
    HealthBridgeEntry entry = {
      .type       = (HealthBridgeType)item.type,
      .value      = item.value,
      .value2     = item.value2,
      .end        = (time_t)item.end,
      .duration_s = item.duration_s,
      .automatic  = (item.op_flags & HB_FLAG_AUTO) != 0,
    };
    s_receiver(&entry, (item.op_flags & 0x0F) == HB_OP_SUB, s_receiver_ctx);
  }
  if (n > 0) {
    persist_write_data(s_seen_key, &s_seen, sizeof(s_seen));
    s_want_ack = true;  // also for repeats, so the phone moves on
    send_later(0);
  }
  return true;
}
