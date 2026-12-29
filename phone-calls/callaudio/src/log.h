/* From https://github.com/muserooms/echo (MIT License, Copyright (c) 2026 Tsuyoshi Tsurushima). See THIRD_PARTY_NOTICES.md. */
#pragma once
#include <android/log.h>
#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "callaudio", __VA_ARGS__)
