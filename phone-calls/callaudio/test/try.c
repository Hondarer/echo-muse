/*
 * Runs the chip's sound devices on the Echo Show for some seconds as in a call, but without one: our voice is silence and what comes
 * in is thrown away. Something else plays on the speaker meanwhile, to see whether both keep their pace. Not a part of callaudio.
 * As root, while callaudio is idle: try <seconds> [clock]. With clock it keeps the time by itself and not by device 11, which may be
 * silent without a call.
 */
#include <errno.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include "../src/chip.h"

static volatile sig_atomic_t leaving;
static void leave(int s) { (void)s; leaving = 1; }

static long now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000L + t.tv_nsec / 1000000;
}

int main(int argc, char **argv) {
    static const int16_t silence[CHIP_BLOCK];
    int seconds = argc > 1 ? atoi(argv[1]) : 8;
    int by_clock = argc > 2;
    chip_t chip;
    chip_init(&chip);
    /* Device 10 must not close while the speaker plays: only SIGKILL ends this early. */
    signal(SIGTERM, leave); signal(SIGINT, leave); signal(SIGHUP, leave); signal(SIGPIPE, SIG_IGN);
    long start = now_ms(), turns = 0;
    int failed = chip_start(&chip);
    if (failed) printf("no sound devices: %s\n", strerror(errno));
    while (!failed && !leaving && now_ms() - start < seconds * 1000L) {
        int16_t far[CHIP_BLOCK];
        if (by_clock) {
            long wait = start + 16L * turns++ - now_ms();
            if (wait > 0) usleep((useconds_t)wait * 1000);
        } else if (chip_hear(&chip, far)) { printf("device 11: %s\n", strerror(errno)); failed = 1; break; }
        if (chip_say(&chip, silence, CHIP_BLOCK)) { printf("device 10: %s\n", strerror(errno)); failed = 1; }
    }
    const chip_stats_t *s = &chip.stats;
    printf("%d ms x %d: %ld ms, heard %d ms, %u gaps filled, %u samples dropped, slips %u to and %u from the phone, %u restarts\n",
        OUT_MS, OUT_PERIODS, now_ms() - start, (int)(s->blocks * CHIP_BLOCK / MS), s->filled, chip.voice.dropped, s->said_slips, s->heard_slips, s->restarts);
    fflush(stdout);
    chip_stop(&chip);
    while (chip_busy(&chip)) { chip_rest(&chip); usleep(CHIP_REST_MS * 1000); }
    puts("closed");
    return failed;
}
