/* What differs between the generations of the Echo Show 5. */
#pragma once
#include <stdbool.h>
#include <string.h>

/*
 * Whether device 10 has to start again after the speaker (see chip.h), by ro.product.device. The 1st generation (checkers) needs
 * it, as MuseRooms does there. On the 2nd (cronos) it halves the speaker's pace. Not tried here on the 1st generation.
 */
static inline bool restarts_after_speaker(const char *device) { return !strcmp(device, "checkers"); }
