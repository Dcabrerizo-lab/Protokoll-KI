#!/usr/bin/env bash
# Einstieg in die Testbibliothek (docs/testbibliothek.md).
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
case "${1:-}" in
  vertrieb)   python3 "$root/scripts/tests/vertriebsreife_check.py" ;;
  schnell)    python3 "$root/scripts/tests/vertriebsreife_check.py" && python3 "$root/scripts/ios/gen_fixtures.py" --check &&
              cd "$root/pc" && python3 -m pytest -q -p no:cacheprovider tests/test_regression.py tests/test_parity.py \
                tests/test_ios_parity.py tests/test_aufgaben.py tests/test_vertriebsreife.py tests/test_fuzz.py \
                tests/test_golden.py tests/test_mutation_luecken.py tests/test_datenschutz_paritaet.py ;;
  auswahl)    cd "$root" && python3 scripts/tests/auswahl.py "${2:-origin/main}" ;;
  fuzz)       cd "$root/pc" && PK_FUZZ_N="${2:-5000}" python3 -m pytest -q -p no:cacheprovider tests/test_fuzz.py ;;
  mutation)   cd "$root" && python3 scripts/tests/mutation.py "${@:2}" ;;
  regression) cd "$root/pc" && python3 -m pytest -q -p no:cacheprovider tests/test_regression.py ;;
  pc)         cd "$root/pc" && python3 -m pytest -q -p no:cacheprovider "${@:2}" ;;
  android)    cd "$root" && ./gradlew --no-daemon testDebugUnitTest "${@:2}" ;;
  ios)        cd "$root/ios/Core" && swift test "${@:2}" ;;
  liste)
    echo "PC/Hausserver (pytest):   $(grep -rhoE '^def test_' "$root/pc/tests" | wc -l) Tests in $(ls "$root"/pc/tests/test_*.py | wc -l) Dateien"
    echo "Android JVM:              $(grep -rhoE '@Test' "$root/app/src/test" | wc -l) Tests"
    echo "Android Gerät (Emulator): $(grep -rhoE '@Test' "$root/app/src/androidTest" | wc -l) Tests"
    echo "iPhone-Kern:              $(grep -rhoE 'func test[A-Za-z0-9_]*\(' "$root/ios/Core/Tests" | wc -l) Tests"
    echo "Ende-zu-Ende-Skripte:     $(ls "$root"/scripts/e2e/*.sh | wc -l)"
    echo "Regressionsfälle:         $(grep -cE '^\| P[0-9]{4}-' "$root/docs/testbibliothek.md")" ;;
  *) sed -n '1,22p' "$root/docs/testbibliothek.md"; echo; echo "Aufruf: $0 schnell|vertrieb|auswahl|fuzz|mutation|regression|pc|android|ios|liste" ;;
esac
