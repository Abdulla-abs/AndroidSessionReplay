# Session Replay core — consumer R8 rules
# Bootstrap is loaded reflectively from SessionReplayInstaller / Application onCreate.
-keep class fun.abbas.replay.recorder.SessionReplayCoreBootstrap { *; }
-keep class fun.abbas.replay.recorder.api.SessionReplay { *; }
# Public Compose Modifier extensions live on the Kotlin file facade JVM class
# (fun Modifier.replayCapture / replayLazyListCapture → ReplayComposeModifiersKt).
-keep class fun.abbas.replay.recorder.api.ReplayComposeModifiersKt { *; }
