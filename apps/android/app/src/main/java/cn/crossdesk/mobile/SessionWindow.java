package cn.crossdesk.mobile;

import android.app.Activity;
import android.graphics.Color;
import android.os.Build;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

/** Shared production/test window policy; only remote sessions are immersive. */
final class SessionWindow {
    @SuppressWarnings("deprecation")
    static void apply(Activity activity, boolean session, boolean fullscreen) {
        Window window=activity.getWindow();
        boolean immersive=session&&fullscreen;
        window.setStatusBarColor(session?Color.TRANSPARENT:MobileUi.BACKGROUND);
        window.setNavigationBarColor(session?Color.TRANSPARENT:MobileUi.CARD);
        if(Build.VERSION.SDK_INT>=28){
            WindowManager.LayoutParams attributes=window.getAttributes();
            attributes.layoutInDisplayCutoutMode=immersive?WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES:WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT;
            window.setAttributes(attributes);
        }
        if(Build.VERSION.SDK_INT>=30){
            if(Build.VERSION.SDK_INT<35)window.setDecorFitsSystemWindows(!session);
            WindowInsetsController controller=window.getInsetsController();
            if(controller!=null){
                int light=WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS|WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(session?0:light,light);
                if(immersive){
                    controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    controller.hide(WindowInsets.Type.systemBars());
                }else controller.show(WindowInsets.Type.systemBars());
            }
        }else{
            window.getDecorView().setSystemUiVisibility(immersive?
                View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_STABLE:
                session?0:View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
    }
    private SessionWindow(){}
}
