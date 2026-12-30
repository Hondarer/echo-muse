/* Runs a call on pretend sound devices, to see what device 10 does when the speaker starts. On any computer: see build.sh. */
#include <stdio.h>
#include <string.h>
#include <fcntl.h>
#include "../src/chip.h"
#include "../src/device.h"
#include "../src/pcm.h"

static int resets;
static unsigned waiting, turn;
int pcm_open(const char *path, int out, unsigned period, unsigned periods) { (void)path; (void)out; (void)period; (void)periods; return open("/dev/null", O_RDWR); }
int pcm_read(int fd, int16_t *frames, unsigned count, unsigned *slips) { (void)fd; (void)slips; memset(frames, 0, count * 4); return 0; }
int pcm_write(int fd, const int16_t *frames, unsigned count, unsigned *slips) { (void)fd; (void)frames; (void)slips; waiting += count; return 0; }
unsigned pcm_waiting(int fd) { (void)fd; return waiting; }
int pcm_reset(int fd) { (void)fd; resets++; waiting = 0; return 0; }
/* The speaker starts once, at the 20th block. */
void speaker_look(speaker_t *s) { s->started = turn == 20; s->open = turn >= 20; }

static int call(const char *device) {
    int16_t block[CHIP_BLOCK];
    chip_t chip;
    chip_init(&chip, restarts_after_speaker(device));
    resets = 0;
    waiting = 0;
    if (chip_start(&chip)) return -1;
    for (turn = 1; turn <= 60; turn++) {
        if (chip_hear(&chip, block) || chip_say(&chip, block, CHIP_BLOCK)) return -1;
        waiting -= waiting < CHIP_BLOCK ? waiting : CHIP_BLOCK;
    }
    return resets == (int)chip.stats.restarts ? resets : -1;
}

int main(void) {
    static const struct { const char *device; int restarts; } want[] = {{"checkers", 1}, {"cronos", 0}, {"crown", 0}, {"", 0}};
    for (unsigned i = 0; i < sizeof want / sizeof *want; i++) {
        int got = call(want[i].device);
        if (got != want[i].restarts) { printf("FAILED: '%s' starts device 10 again %d times, not %d\n", want[i].device, got, want[i].restarts); return 1; }
    }
    puts("chip: ok");
    return 0;
}
