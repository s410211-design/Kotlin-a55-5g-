# A55 AutoBoost implementation notes

## Scope
Global device-wide control. The controller does not query the foreground app, game package, or app whitelist.

## Runtime modules
- `Sensor.kt`: whole-device CPU load, GPU busy percentage, reported clocks, and thermal readings.
- `Controller.kt`: separate CPU/GPU load levels, two-sample upward hysteresis, four-sample downward hysteresis.
- `Thermal.kt`: thermal override states; unknown temperature data fails safe.
- `CpuGpu.kt`: single privileged access gateway, frequency-table normalization, write/readback, and conditional restore journal.
- `MainService.kt`: foreground service, one worker loop, persistent status notification, notification Stop action.
- `MainActivity.kt`: minimal Start / Stop UI.

## Control rules
- Only CPU `scaling_min_freq` and GPU `gpu_min_clock` are writable.
- CPU maximum frequency, GPU maximum frequency, governor, voltage, and thermal trip points are never modified.
- GPU targets are selected from the A55-validated operating-point list.
- CPU targets are normalized against the runtime policy's available frequencies and current maximum.
- Thermal states override load demand. Missing thermal data restores original values and prevents boosting.
- CPU and GPU demand are independent; missing GPU telemetry returns the GPU target to its base level.
- Every write is read back. Any failed write causes a restore attempt and the service reports failure.
- Restore is conditional: only values still matching the app's last applied value are restored. External changes are preserved.
- A failed restore retains its journal entry for a later retry.

## Temperature thresholds
Initial conservative thresholds (must be validated against the retail firmware's sensor labels and real measurements):
- Warm: skin 39 C, battery 40 C, internal 70 C.
- Hot: skin/battery 42 C, internal 78 C.
- Critical: skin/battery 44 C, internal 85 C.

Samsung's native thermal management remains enabled and authoritative. These thresholds only reduce/stop this app's requested minimum clocks; they do not modify kernel thermal policy.

## First device test checklist
1. Confirm KernelSU/TMG root prompt and UID 0.
2. Confirm the detected policy paths and GPU path match the actual firmware.
3. Confirm temperature labels and units; compare skin temperature with Samsung's thermal monitor.
4. Start with the phone idle and verify no boost above the base minimums.
5. Apply sustained CPU-only load; confirm CPU changes while GPU stays at base.
6. Apply GPU-only load; confirm GPU changes independently.
7. Confirm warm/hot/critical thermal override and no changes to maximum limits.
8. Stop from the notification and verify original values return.
9. Change a control externally while active; confirm restore does not overwrite that external value.
10. Run a sustained test and check battery drain, thermal behavior, and frequency oscillation.

## Build
GitHub Actions runs unit tests and assembles a debug APK only after the implementation branch is ready for its first full build. The APK is a test build, not a claim of validated performance gains.
