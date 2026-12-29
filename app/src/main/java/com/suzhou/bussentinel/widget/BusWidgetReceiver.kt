package com.suzhou.bussentinel.widget

import androidx.glance.appwidget.GlanceAppWidgetReceiver

class BusWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = BusGlanceWidget()
}
