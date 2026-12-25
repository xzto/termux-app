CC ?= cc
CFLAGS ?= -O2 -g
WARN = -std=c99 -Wall -Wextra -Wpedantic -Wshadow
CPPFLAGS += -D_POSIX_C_SOURCE=200809L
LDFLAGS ?=
BIN = protocol-showcase
SRC = src/protocol_showcase.c
CAT_HDR = src/cat_images.h

NDK_VERSION := 29.0.14206865
ANDROID_NDK ?= $(or $(firstword $(wildcard $(ANDROID_NDK_HOME) $(ANDROID_HOME)/ndk/$(NDK_VERSION) $(HOME)/opt/android-build/android-sdk/ndk/$(NDK_VERSION))),$(HOME)/opt/android-build/android-sdk/ndk/$(NDK_VERSION))
NDK_BIN = $(ANDROID_NDK)/toolchains/llvm/prebuilt/linux-x86_64/bin
ANDROID_API ?= 24

.PHONY: all test android clean

all: $(BIN)

$(BIN): $(SRC) $(CAT_HDR)
	$(CC) $(CPPFLAGS) $(CFLAGS) $(WARN) -o $@ $(SRC) $(LDFLAGS)

test: $(BIN)
	./$(BIN) --self-test
	sh tests/check.sh ./$(BIN)
	python3 tests/pty_clipboard_paste.py ./$(BIN)

android:
	@test -d "$(NDK_BIN)" || { echo "NDK not found at $(ANDROID_NDK); set ANDROID_NDK=..."; exit 1; }
	mkdir -p build/android/x86_64 build/android/aarch64
	$(NDK_BIN)/x86_64-linux-android$(ANDROID_API)-clang $(CPPFLAGS) $(CFLAGS) $(WARN) -o build/android/x86_64/protocol-showcase $(SRC) $(LDFLAGS)
	$(NDK_BIN)/aarch64-linux-android$(ANDROID_API)-clang $(CPPFLAGS) $(CFLAGS) $(WARN) -o build/android/aarch64/protocol-showcase $(SRC) $(LDFLAGS)
	@ls -l build/android/x86_64/protocol-showcase build/android/aarch64/protocol-showcase

clean:
	rm -f $(BIN)
	rm -rf build
