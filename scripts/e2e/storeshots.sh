#!/usr/bin/env bash
# Bildschirmfotos für den Play Store: echte App, erfundene Beispieldaten (StoreShotsTest), 1080 × 1920.
# Ergebnis: e2e-out/store/*.png (Artefakt); Rahmen und Bildtexte: scripts/store/make_store.py
source scripts/e2e/common.sh
TEST_APK=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
install_app
adb install -r "$TEST_APK" > /dev/null && pass "Gerätetest-APK installiert"
adb shell wm size 1080x1920
adb shell wm density 420
# aufgeräumte Statusleiste (Uhrzeit 9:41, volles Netz, voller Akku, keine Mitteilungen)
adb shell settings put global sysui_demo_allowed 1
adb shell am broadcast -a com.android.systemui.demo -e command enter > /dev/null
adb shell am broadcast -a com.android.systemui.demo -e command clock -e hhmm 0941 > /dev/null
adb shell am broadcast -a com.android.systemui.demo -e command battery -e level 100 -e plugged false > /dev/null
adb shell am broadcast -a com.android.systemui.demo -e command network -e wifi show -e level 4 > /dev/null
adb shell am broadcast -a com.android.systemui.demo -e command network -e mobile show -e datatype none -e level 4 > /dev/null
adb shell am broadcast -a com.android.systemui.demo -e command notifications -e visible false > /dev/null
adb shell svc power stayon true; adb shell wm dismiss-keyguard 2>/dev/null || true
timeout 900 adb shell am instrument -w -r -e class de.protokollki.StoreShotsTest \
  $PKG.test/androidx.test.runner.AndroidJUnitRunner | tee "$OUT/instrument.txt"
mkdir -p "$OUT/store"
for f in $(adb shell run-as $PKG ls files/store 2>/dev/null | tr -d '\r'); do
  adb exec-out run-as $PKG cat "files/store/$f" > "$OUT/store/$f"
done
n=$(ls "$OUT/store" 2>/dev/null | wc -l)
if grep -q "^OK (" "$OUT/instrument.txt" && [ "$n" -ge 8 ]; then pass "Store-Bilder: $n"; else fail "Store-Bilder unvollständig ($n): $(grep -E 'FAILURES|Exception|Error' "$OUT/instrument.txt" | head -3 | tr '\n' ' ')"; fi
adb shell wm size reset; adb shell wm density reset
summary
