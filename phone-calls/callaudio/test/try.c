/*
 * Runs the chip's sound devices on the Echo Show for some seconds as in a call, but without one: our voice is silence and what comes
 * in is thrown away. Something else plays on the speaker meanwhile, to see whether both keep their pace. Not a part of callaudio.
 * As root, while callaudio is idle: try <seconds> [clock], or: try ask, which prints what the devices allow. With clock it keeps the
 * time by itself and not by device 11, which may be silent without a call.
 */
#include <errno.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <fcntl.h>
#include <sys/ioctl.h>
#include <sound/asound.h>
#include <sys/system_properties.h>
#include "../src/chip.h"
#include "../src/device.h"

/* Build with -DRESTART=0 or 1 to try the way of the other generation. */
#ifndef RESTART
#define RESTART restarts_after_speaker(device)
#endif

static volatile sig_atomic_t leaving;
static void leave(int s) { (void)s; leaving = 1; }

static long now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000L + t.tv_nsec / 1000000;
}

/* What the device allows. Opens it for a moment and starts nothing. */
static void ask(const char *path) {
    static const struct { int param; const char *name; } asked[] = {
        {SNDRV_PCM_HW_PARAM_RATE, "rate"}, {SNDRV_PCM_HW_PARAM_CHANNELS, "channels"}, {SNDRV_PCM_HW_PARAM_PERIOD_SIZE, "period"},
        {SNDRV_PCM_HW_PARAM_PERIODS, "periods"}, {SNDRV_PCM_HW_PARAM_BUFFER_SIZE, "buffer"}, {SNDRV_PCM_HW_PARAM_PERIOD_BYTES, "period bytes"},
        {SNDRV_PCM_HW_PARAM_BUFFER_BYTES, "buffer bytes"}};
    int fd = open(path, O_RDWR | O_CLOEXEC);
    if (fd < 0) { printf("%s: %s\n", path, strerror(errno)); return; }
    struct snd_pcm_hw_params h;
    memset(&h, 0, sizeof h);
    memset(h.masks, 0xff, sizeof h.masks);
    for (int n = 0; n <= SNDRV_PCM_HW_PARAM_LAST_INTERVAL - SNDRV_PCM_HW_PARAM_FIRST_INTERVAL; n++) h.intervals[n].max = ~0u;
    /* 16 kHz, 2 channels, 16 bit, as in a call. */
    struct snd_interval *rate = &h.intervals[SNDRV_PCM_HW_PARAM_RATE - SNDRV_PCM_HW_PARAM_FIRST_INTERVAL];
    struct snd_interval *channels = &h.intervals[SNDRV_PCM_HW_PARAM_CHANNELS - SNDRV_PCM_HW_PARAM_FIRST_INTERVAL];
    rate->min = rate->max = 16000; channels->min = channels->max = 2;
    memset(&h.masks[SNDRV_PCM_HW_PARAM_FORMAT - SNDRV_PCM_HW_PARAM_FIRST_MASK], 0, sizeof h.masks[0]);
    h.masks[SNDRV_PCM_HW_PARAM_FORMAT - SNDRV_PCM_HW_PARAM_FIRST_MASK].bits[0] = 1u << SNDRV_PCM_FORMAT_S16_LE;
    h.rmask = ~0u;
    if (ioctl(fd, SNDRV_PCM_IOCTL_HW_REFINE, &h)) printf("%s: %s\n", path, strerror(errno));
    else for (unsigned i = 0; i < sizeof asked / sizeof *asked; i++) {
        const struct snd_interval *v = &h.intervals[asked[i].param - SNDRV_PCM_HW_PARAM_FIRST_INTERVAL];
        printf("%s %s: %u to %u\n", path, asked[i].name, v->min, v->max);
    }
    close(fd);
}

int main(int argc, char **argv) {
    static const int16_t silence[CHIP_BLOCK];
    int seconds = argc > 1 ? atoi(argv[1]) : 8;
    int by_clock = argc > 2;
    if (argc > 1 && !strcmp(argv[1], "ask")) { ask("/dev/snd/pcmC0D10p"); ask("/dev/snd/pcmC0D11c"); return 0; }
    char device[PROP_VALUE_MAX] = "";
    __system_property_get("ro.product.device", device);
    chip_t chip;
    chip_init(&chip, RESTART);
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
