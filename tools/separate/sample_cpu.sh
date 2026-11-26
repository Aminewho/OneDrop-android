#!/bin/sh
# While a test runs on the phone: every 2 s, the CPUs' current frequencies (MHz, cpu0-7) and which
# CPU each of separate_test's threads last ran on (PSR), with the thermal status. To see whether
# the fast cores run at full speed and hold the model's threads.
#   sh tools/separate/sample_cpu.sh [seconds] > tools/out/separate/cpu.log
export MSYS_NO_PATHCONV=1
ADB="${ADB:-$LOCALAPPDATA/Android/Sdk/platform-tools/adb}"
"$ADB" shell "end=\$((\$(date +%s) + ${1:-240})); while [ \$(date +%s) -lt \$end ]; do
  p=\$(pidof separate_test)
  f=''; for c in 0 1 2 3 4 5 6 7; do f=\"\$f \$((\$(cat /sys/devices/system/cpu/cpu\$c/cpufreq/scaling_cur_freq) / 1000))\"; done
  t=''; [ -n \"\$p\" ] && t=\$(ps -T -o PSR=,PCPU= -p \$p | awk '{printf \"%s:%s \", \$1, \$2}')
  echo \"\$(date +%H:%M:%S) MHz\$f | status \$(dumpsys thermalservice | grep -oE 'Thermal Status: [0-9]' | cut -d' ' -f3) | threads cpu:%cpu \$t\"
  sleep 2
done" | tr -d '\r'
