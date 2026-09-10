# Session Replay file (legacy) — consumer R8 rules
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault,*Annotation*

-keepclassmembers class ** {
    *** Companion;
}
-keepclasseswithmembers class ** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep class fun.abbas.replay.recorder.writer.model.** { *; }
-keep class fun.abbas.replay.recorder.writer.AtomicFileMoves { *; }
-keep class fun.abbas.replay.recorder.writer.PendingReplayRecovery { *; }
-keep class fun.abbas.replay.recorder.writer.PendingReplayResult { *; }
-keep class fun.abbas.replay.recorder.writer.PendingReplayResult$* { *; }
-keep class fun.abbas.replay.recorder.writer.RecordingDestination { *; }
-keep class fun.abbas.replay.recorder.writer.RecordingDestination$* { *; }
