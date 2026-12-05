# Service Control porting notes

This file is preserved by the clean upstream import workflow.

The clean branch must be based on Wcoom/honk-android, not on the previous
Honk-Android-App implementation. The desired result is a Honk-only BoxProxy
client with AsteriskBOX-style Service Control semantics.

Do not copy AsteriskBOX's sing-box engine, asteriskd, or unrelated runtime.
Port the Service Control model only:
- declarative trigger settings and validation;
- a persistent controller independent of honk-core process lifetime;
- a serialized supervisor for start/stop/restart;
- actual process/datapath reconciliation;
- network, SSID/BSSID, schedule and screen-state triggers;
- robust restart/recovery and UI operation state.

Wcoom's boxctl remains the Honk service adapter. Network observation is an
input to the controller, not the controller itself. Keep Doona and the official
honk-core dataplane unchanged unless a demonstrated compatibility issue
requires a narrowly scoped patch.

The upstream import is the first phase. The APK rebuild is gated on obtaining
the matching upstream BoxProxy Honk base APK required by Wcoom's build script;
never substitute a random or incompatible BoxProxy APK.
