# The offline cache includes serialized 1.34 classes. Retain the wire names and fields.
-keep class ru.mkeiit.schedule.** implements java.io.Serializable { *; }
