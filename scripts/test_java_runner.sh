#!/usr/bin/env bash
# Starts the code runner on this machine and checks that a program which never
# ends, waits for input or prints without stopping cannot hold the runner up.
#
#   bash scripts/test_java_runner.sh
#
# Needs a JDK (javac, java) and python3. Uses 127.0.0.1 only.

set -uo pipefail

PORT="${RUNNER_PORT:-8599}"
URL="http://127.0.0.1:${PORT}/java"
WORK="$(mktemp -d)"
FAILED=0

cleanup() {
  [[ -n "${RUNNER_PID:-}" ]] && kill "${RUNNER_PID}" 2>/dev/null
  rm -rf "${WORK}"
}
trap cleanup EXIT

javac -d "${WORK}/classes" "$(dirname "$0")/../runner/Runner.java" || exit 1
RUNNER_HOST=127.0.0.1 RUNNER_PORT="${PORT}" java -cp "${WORK}/classes" Runner > "${WORK}/runner.log" 2>&1 &
RUNNER_PID=$!

for _ in $(seq 1 50); do
  grep -q "listening" "${WORK}/runner.log" && break
  sleep 0.1
done

# run NAME MAX_SECONDS EXPECTED_TEXT <<< 'java source'
run() {
  local name="$1" max="$2" expect="$3" code started elapsed reply
  code="$(cat)"
  started=$(date +%s.%N)
  reply="$(python3 -c 'import json,sys; print(json.dumps({"code": sys.stdin.read()}))' <<< "${code}" \
    | curl -s --max-time "${max}" -H 'Content-Type: application/json' -d @- "${URL}")"
  elapsed=$(python3 -c "print(round($(date +%s.%N) - ${started}, 1))")
  if [[ "${reply}" == *"${expect}"* ]]; then
    echo "PASS  ${name} (${elapsed}s)"
  else
    echo "FAIL  ${name} (${elapsed}s, wanted \"${expect}\", got: ${reply:0:120})"
    FAILED=1
  fi
}

run "hello world" 10 "hello" <<'JAVA'
public class Hello { public static void main(String[] a) { System.out.println("hello"); } }
JAVA

run "compile error" 10 "Compilation error" <<'JAVA'
public class Broken { public static void main(String[] a) { int x = ; } }
JAVA

run "loop that never ends" 10 "timed out" <<'JAVA'
public class Spin { public static void main(String[] a) { while (true) { } } }
JAVA

run "loop that prints forever" 10 "timed out" <<'JAVA'
public class Chatter { public static void main(String[] a) { while (true) { System.out.println("x"); } } }
JAVA

run "program that waits for input" 10 "NoSuchElementException" <<'JAVA'
import java.util.Scanner;
public class Ask { public static void main(String[] a) { System.out.println(new Scanner(System.in).nextLine()); } }
JAVA

run "program that sleeps past the limit" 10 "timed out" <<'JAVA'
public class Nap { public static void main(String[] a) throws Exception { Thread.sleep(60000); } }
JAVA

run "large output is cut off" 10 "Output cut off" <<'JAVA'
public class Big { public static void main(String[] a) { for (int i = 0; i < 20000; i++) System.out.println("line " + i + " padding padding padding"); } }
JAVA

# A stuck program must not hold up the next request.
python3 -c 'import json; print(json.dumps({"code": "public class Stuck { public static void main(String[] a) { while (true) { } } }"}))' \
  | curl -s --max-time 10 -H 'Content-Type: application/json' -d @- "${URL}" > /dev/null &
STUCK_PID=$!
sleep 0.3
run "hello while another program is stuck" 2.5 "hello" <<'JAVA'
public class Hello2 { public static void main(String[] a) { System.out.println("hello"); } }
JAVA
wait "${STUCK_PID}" 2>/dev/null

[[ "${FAILED}" -eq 0 ]] && echo "All runner checks passed." || { echo "Some runner checks failed."; exit 1; }
