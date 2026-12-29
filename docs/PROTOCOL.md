# Protocol, version 1

Only needed if you cannot use `watch/health_bridge.c`.

## Item

Every entry is 24 bytes, little endian.

| Offset | Type | Field | Meaning |
|---|---|---|---|
| 0 | uint8 | version | 1 |
| 1 | uint8 | op and flags | low 4 bits: 0 = add, 1 = subtract. `0x10` = measured automatically |
| 2 | uint16 | type | code from `HealthBridgeType` in `watch/health_bridge.h` |
| 4 | uint32 | end | Unix time in seconds, UTC |
| 8 | uint32 | duration | seconds before `end`, 0 = a single moment |
| 12 | int32 | value | unit depends on the type |
| 16 | int32 | value2 | diastolic pressure, otherwise 0 |
| 20 | uint16 | nonce | different for every start of the watchapp |
| 22 | uint16 | counter | goes up by one for every item |

The bridge recognises repeats by the content of the item together with the watchapp and the watch. Two separate entries must therefore differ in at least one byte, which nonce and counter ensure.

## Transport

**Data logging (recommended).** Session tag `0x48425247` ("HBRG"), type `DATA_LOGGING_BYTE_ARRAY`, item length 24. The watch stores the data until the phone has it. Call `data_logging_finish()` to have it sent at once. Otherwise the firmware waits up to 15 minutes while the app stays open.

**AppMessage.** Key `1212305991` (`0x48425247`, the same number as the tag), value: a byte array with one or more items. Works only while the watchapp is open and the phone is connected.

In both cases `package.json` has to name the bridge as `companionApp`, see the [README](../README.md).

## Receiving entries of other sources

A watchapp that the user allowed can receive the entries that reached the bridge from other allowed sources. Its own entries are never sent back. Entries older than 7 days are not sent. All values are byte arrays, numbers little endian.

| Direction | Key | Value |
|---|---|---|
| watch → phone | `0x48425253` ("HBRS") | version `1` (1 byte), then the wanted type codes (2 bytes each, up to 16) |
| phone → watch | `0x48425245` ("HBRE") | list id (4 bytes), then up to 10 items |
| watch → phone | `0x48425241` ("HBRA") | list id and number of the last item received (4 bytes each) |

1. When it opens, the watchapp sends HBRS. The bridge always answers with HBRE, with no items if there is nothing new. Without an answer within 5 seconds, the watchapp may send HBRS again.
2. Items have the usual 24-byte layout. `nonce` and `counter` hold the item's number (low and high half). Numbers only grow, but not by one.
3. The watchapp keeps the list id and the highest number it has handled, ignores items up to that number, and answers with HBRA. The bridge then sends the next items. Items that arrive while the watchapp is open come without being asked.
4. A different list id means the bridge started a new list, for example after it was reinstalled. The watchapp then starts again at 0.
5. `subtract` items take an amount back, as sent by their source.

## Rules

- `subtract` works for amounts and counts (types 1 to 3 and 30 to 36). It reduces the newest entries of the same watchapp, type and local day. What is left over is dropped.
- A time in the future is set to the time of arrival. More than 24 hours ahead is rejected.
- Items that are not valid are shown in the app with the reason. They do not stop the rest of the batch.
- Type codes and units never change. New types get new codes.
