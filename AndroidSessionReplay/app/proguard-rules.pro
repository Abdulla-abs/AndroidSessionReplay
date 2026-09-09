# Android Session Replay — R8 / ProGuard rules (release)

-keepattributes SourceFile,LineNumberTable,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,AnnotationDefault,*Annotation*
-renamesourcefileattribute SourceFile

# -----------------------------------------------------------------------------
# kotlinx.serialization — kept primarily via library consumer-rules; demo extras below
# -----------------------------------------------------------------------------
-keepclassmembers class ** {
    *** Companion;
}

-keepclasseswithmembers class ** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep class fun.abbas.replay.performance.PerformanceSummaryDocument { *; }
-keep class fun.abbas.replay.performance.DeviceInfo { *; }
-keep class fun.abbas.replay.performance.RunConfig { *; }
-keep class fun.abbas.replay.performance.ResultMetrics { *; }

# Demo process-scoped PAK + last finished file for export (Application named in Manifest)
-keep class fun.abbas.replay.DemoApp { *; }
-keep class fun.abbas.replay.recorder.DemoPortableKeySession { *; }
-keep class fun.abbas.replay.recorder.DemoReplayArtifacts { *; }
-keep class fun.abbas.replay.recorder.DemoReplayFileExport { *; }

