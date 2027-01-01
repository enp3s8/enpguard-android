APP_ABI := arm64-v8a x86_64
APP_PLATFORM := android-26
APP_OPTIM := release
APP_CFLAGS := -O2 -fPIC
APP_LDFLAGS := -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384
