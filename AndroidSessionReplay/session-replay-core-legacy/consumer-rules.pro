# Session Replay core (legacy) — consumer R8 rules
# Bootstrap is loaded reflectively from SessionReplayInstaller / Application onCreate.
-keep class fun.abbas.replay.recorder.SessionReplayCoreBootstrap { *; }
-keep class fun.abbas.replay.recorder.api.SessionReplay { *; }
