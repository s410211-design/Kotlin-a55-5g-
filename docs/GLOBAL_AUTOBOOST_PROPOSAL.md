# Global A55 AutoBoost — implementation proposal

## Scope
This is a device-wide controller. It does not detect, whitelist, or distinguish foreground apps or games. It responds only to whole-device CPU/GPU load and trustworthy thermal readings.

Target for first validation: Samsung Galaxy A55 5G (SM-A5560), Exynos 1480, Xclipse 530. Other devices must remain read-only/unsupported until their controls are independently detected and validated.

## Minimal architecture
Keep the first implementation to five small Kotlin files:

- `Sensor.kt`: read CPU/GPU load, current clocks, and thermal readings; return typed unavailable/error states.
- `Controller.kt`: one deterministic policy loop; map load/temperature to target minimum clocks with hysteresis and rate limits.
- `Thermal.kt`: thermal safety state and conservative caps; never write thermal controls or disable platform thermal management.
- `CpuGpu.kt`: allowlisted A55 CPU/GPU sysfs access, backup, write/readback verification, and conditional restore.
- `MainService.kt`: foreground-service lifecycle, single polling job, start/stop, and notification.

No database, plugin system, game profiles, per-app rules, HUD, or multi-layer abstraction in the first milestone.

## Control policy
- Never force a permanent maximum clock. Prefer adjusting verified minimum-frequency controls while leaving maximum limits at the stock values.
- Increase requested minimum clocks in small steps when sustained device-wide load rises.
- Reduce requested minimum clocks more slowly after load falls (hysteresis) to avoid oscillation.
- Thermal state always overrides load demand. As temperature rises, lower the requested minimums; at the stop threshold, restore original values and suspend boosting.
- Never disable thermal protection, edit thermal trip points, change voltage, or exceed stock frequency limits.
- If a required sensor becomes stale, invalid, or unavailable, fail safe: stop increasing clocks and move toward restore.
- Restore only when the current node value still equals the value last written by this app; preserve external changes.

## First milestone
1. Read-only sensor discovery and source validation on the actual SM-A5560 firmware.
2. Unit-test parsers and controller decisions using recorded/synthetic inputs.
3. Implement write journal and conditional restore for only the already verified CPU/GPU controls.
4. Add the foreground service and a minimal start/stop/status UI.
5. Run GitHub Actions build and unit tests; only then prepare an APK for device validation.

## Known verified write targets (observed on the user's A55; re-probe at runtime)
- CPU policy0/policy4: `scaling_min_freq`, `scaling_max_freq`, `scaling_governor`.
- GPU: `/sys/kernel/gpu/gpu_min_clock`, `gpu_max_clock`, `gpu_governor`.
- `gpu_clock` is read-only and must not be used as a write target.
- Previously confirmed GPU frequency table: 450000, 544000, 648000, 750000, 864000, 960000, 1025000, 1152000, 1300000 kHz.
- Previously confirmed CPU max limits: policy0 2050000 kHz; policy4 2750000 kHz.

These are historical device observations, not hardcoded assumptions. Every run must rediscover paths, read original values, validate ranges, and confirm write/readback before reporting success.

## Validation requirements
- No foreground-app/package queries in the controller.
- Sensor errors never become zero load or zero temperature.
- Hysteresis prevents rapid min-clock oscillation.
- Thermal override has priority over load-based boost.
- Stock max limits remain unchanged in the first milestone.
- Writes are serialized, bounded, cancellable, and read back.
- Restore does not overwrite external changes.
- Stop/service death cancels polling and attempts safe conditional restore.
- Tests cover missing sensors, malformed values, stale samples, counter reset, rapid load changes, thermal escalation, and write failures.

## Build and release status
This document is a proposal/foundation only. No APK or runtime behavior is claimed until source implementation, CI, and A55 device validation pass.
