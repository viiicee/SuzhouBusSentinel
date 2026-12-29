# Preserve the names used by the bus contract, Room schema and Glance action dispatch.
-keepclassmembers class com.suzhou.bussentinel.data.api.**Dto { <fields>; }
-keepclassmembers @androidx.room.Entity class * { <fields>; }
-keep class * implements androidx.glance.appwidget.action.ActionCallback { public <init>(); }
-keep class com.suzhou.bussentinel.widget.BusGlanceWidget { public <init>(); }
-keep class com.suzhou.bussentinel.widget.** extends androidx.work.ListenableWorker { public <init>(...); }
