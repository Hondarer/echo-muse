/* From https://github.com/muserooms/echo (MIT License, Copyright (c) 2026 Tsuyoshi Tsurushima). See THIRD_PARTY_NOTICES.md. */
/*
 * The call's sound at the Bluetooth chip: device 11 brings the caller, device 10 takes our voice.
 * 16 kHz, 1 channel, 16 bit here.
 *
 * Device 10 shares interrupt 1 with the speaker, which leads to two rules:
 * - Closing device 10 switches the interrupt off. If Android is using the speaker then, its audio service
 *   hangs, and the screen with it. So after a call device 10 plays silence until the speaker is closed.
 * - The one that starts last sets how often the interrupt comes. On the 1st generation the speaker can leave it too
 *   slow for itself, so device 10 starts again after it. On the 2nd the speaker keeps its pace as long as device 10
 *   does not start again: with that, half of the caller's sound was lost.
 */
#pragma once
#include <stdbool.h>
#include <stdint.h>
#include "queue.h"
#include "sound.h"
#include "speaker.h"

/* Measured on the Echo Show 5, 2nd generation. It takes 1 to 4 periods. 16 ms works as well. test/try.c is built with other values, to measure them. */
#ifndef OUT_MS
#define OUT_MS 24
#define OUT_PERIODS 4
#endif
enum { CHIP_BLOCK = 16 * MS };  /* what chip_hear brings */

typedef struct {
    unsigned blocks, heard_slips, said_slips, filled, restarts;
} chip_stats_t;

typedef struct {
    int in, out;       /* -1 when closed */
    bool restarts;     /* device 10 starts again after the speaker */
    speaker_t speaker;
    queue_t voice;     /* ours, not yet in device 10 */
    unsigned turn, restart_at, quiet_turns;
    chip_stats_t stats;
} chip_t;

void chip_init(chip_t *c, bool restarts);   /* see device.h */
bool chip_busy(const chip_t *c);            /* device 10 is open and may not simply be closed */
int chip_start(chip_t *c);                  /* for a call */
int chip_hear(chip_t *c, int16_t *block);   /* waits for the next CHIP_BLOCK samples: the call's clock */
/* Our voice, count samples or 0 for none. Call once after each chip_hear. Never waits. */
int chip_say(chip_t *c, const int16_t *samples, unsigned count);
void chip_stop(chip_t *c);                  /* the call is over: device 10 stays on */
void chip_rest(chip_t *c);                  /* call every CHIP_REST_MS until chip_busy is false */

enum { CHIP_REST_MS = 20 };
