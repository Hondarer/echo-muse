/* From https://github.com/muserooms/echo (MIT License, Copyright (c) 2026 Tsuyoshi Tsurushima). See THIRD_PARTY_NOTICES.md. */
/*
 * The socket Echo Muse connects to, made by init as /dev/socket/callaudio. Only Echo Muse gets in.
 * Each message is a block of sound, 16 kHz, 1 channel, 16 bit: the caller one way, our voice the other.
 */
#pragma once
#include <stdint.h>
#include "sound.h"

enum { DOOR_MAX = 40 * MS };  /* samples in a message */

int door_open(void);              /* the listening socket from init, or -1 */
int door_admit(int door);         /* the next visitor if it is Echo Muse, or -1 */
/* Neither waits. door_take: samples in the message, 0 if none waits, -1 when the visitor has left. */
int door_take(int visitor, int16_t *samples);
int door_give(int visitor, const int16_t *samples, unsigned count);  /* 1 sent, 0 no room, -1 left */
