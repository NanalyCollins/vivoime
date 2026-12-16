package io.github.mangi.vivoime

import android.app.Application
import com.itos.coui.material3.CouiMaterial3Style
import com.itos.coui.theme.Coui

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // COUI 规范：M3 宿主必须在 Application 初始化一次默认样式
        Coui.initialize(defaultStyle = CouiMaterial3Style())
    }
}
