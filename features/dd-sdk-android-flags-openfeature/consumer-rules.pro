# protobuf-javalite finds the fields of each generated message by name, including the well-known types that the
# schema imports (Timestamp, Empty), so R8 must keep them.
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite { <fields>; }
