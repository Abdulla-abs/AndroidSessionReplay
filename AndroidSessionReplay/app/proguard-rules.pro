# Android Session Replay — R8 / ProGuard rules (release)

-keepattributes SourceFile,LineNumberTable,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,AnnotationDefault,*Annotation*
-renamesourcefileattribute SourceFile

# -----------------------------------------------------------------------------
# kotlinx.serialization — Replay JSON + ASRENC01 envelope header
# -----------------------------------------------------------------------------
-keepclassmembers class ** {
    *** Companion;
}

-keepclasseswithmembers class ** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep class fun.abbas.replay.recorder.writer.model.** { *; }
-keep class fun.abbas.replay.recorder.crypto.EnvelopeHeader { *; }
-keep class fun.abbas.replay.recorder.crypto.EnvelopeCipherSpec { *; }
-keep class fun.abbas.replay.recorder.crypto.EnvelopeKeySlot { *; }
-keep class fun.abbas.replay.performance.PerformanceSummaryDocument { *; }
-keep class fun.abbas.replay.performance.DeviceInfo { *; }
-keep class fun.abbas.replay.performance.RunConfig { *; }
-keep class fun.abbas.replay.performance.ResultMetrics { *; }

# -----------------------------------------------------------------------------
# Public Recorder API
# -----------------------------------------------------------------------------
-keep class fun.abbas.replay.recorder.api.** { *; }
-keep class fun.abbas.replay.recorder.DefaultReplayRecorder { *; }
-keep class fun.abbas.replay.recorder.crypto.EncryptedReplayOutput { *; }
-keep class fun.abbas.replay.recorder.crypto.ReplayPortableKey { *; }
-keep class fun.abbas.replay.recorder.crypto.ReplayPortableKeyProvider { *; }
-keep class fun.abbas.replay.recorder.crypto.ReplayFileNames { *; }
-keep class fun.abbas.replay.recorder.writer.PendingReplayResult { *; }
-keep class fun.abbas.replay.recorder.writer.PendingReplayResult$* { *; }

# Envelope / crypto / recovery
-keep class fun.abbas.replay.recorder.crypto.ReplayEnvelopeCodec { *; }
-keep class fun.abbas.replay.recorder.crypto.ReplayEnvelopeWriter { *; }
-keep class fun.abbas.replay.recorder.crypto.ReplayEnvelopeIntegrityChecker { *; }
-keep class fun.abbas.replay.recorder.crypto.EnvelopeError { *; }
-keep class fun.abbas.replay.recorder.crypto.EnvelopeError$* { *; }
-keep class fun.abbas.replay.recorder.api.RecorderError { *; }
-keep class fun.abbas.replay.recorder.api.RecorderError$* { *; }
-keep class fun.abbas.replay.recorder.crypto.ReplayKeyWrapper { *; }
-keep class fun.abbas.replay.recorder.crypto.AndroidLocalKeyStore { *; }
-keep class fun.abbas.replay.recorder.crypto.PreparedEncryptionSession { *; }
-keep class fun.abbas.replay.recorder.writer.AtomicFileMoves { *; }
-keep class fun.abbas.replay.recorder.writer.PendingReplayRecovery { *; }

# Demo process-scoped PAK + last finished file for export (Application named in Manifest)
-keep class fun.abbas.replay.DemoApp { *; }
-keep class fun.abbas.replay.recorder.DemoPortableKeySession { *; }
-keep class fun.abbas.replay.recorder.DemoReplayArtifacts { *; }
-keep class fun.abbas.replay.recorder.DemoReplayFileExport { *; }
