# Room adapters and the backup format use generated code and serialization descriptors.
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
-keep @androidx.room.Entity class com.energy.ledger.** { *; }
-keep @androidx.room.Dao class com.energy.ledger.** { *; }
-keep class com.energy.ledger.**_Impl { *; }
-keep @kotlinx.serialization.Serializable class com.energy.ledger.** { *; }
-keep class com.energy.ledger.**$$serializer { *; }
-keepclassmembers class com.energy.ledger.** { *** Companion; }
-keep class com.energy.ledger.data.Full** { *; }
# All OkHttp payload DTOs use kotlinx.serialization or JsonElement.
-keep class com.energy.ledger.data.OpenAiCompatibleClient { *; }
-keep class com.energy.ledger.data.**Worker { *; }

# Keep provider, transport and storage boundary types stable across release builds.
-keep class androidx.security.crypto.** { *; }
-keep class com.google.crypto.tink.** { *; }
-keep class kotlinx.serialization.** { *; }
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
-keep class com.energy.ledger.data.** { *; }
-keep class com.energy.ledger.domain.** { *; }
-keepclassmembers class * extends androidx.lifecycle.ViewModel { public <init>(...); }

# AndroidX DataStore shades protobuf-lite. Its message schema looks fields up by name.
-keep class androidx.datastore.preferences.** { *; }
-keep class * extends androidx.datastore.preferences.protobuf.GeneratedMessageLite { *; }
-keep class com.google.protobuf.** { *; }
-keepattributes SourceFile,LineNumberTable
