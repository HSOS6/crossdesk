package cn.crossdesk.mobile;

import android.content.Context;
import android.graphics.drawable.Drawable;

/** Imported open-source vectors selected against the UU remote-session references.
 * Remote-session only: callers deliberately opt in; home icons are untouched.
 * Attribution and source details: assets/licenses/remote-control-icons.txt.
 */
final class RemoteControlIcons {
    private RemoteControlIcons() { }
    static Drawable drawable(Context context,String name,int color) {
        final int id;
        switch(name) {
            case "controls": id=R.drawable.ic_remote_controls; break;
            case "sliders": case "settings": id=R.drawable.ic_remote_sliders; break;
            case "keyboard": id=R.drawable.ic_remote_keyboard; break;
            case "keyboard_hide": id=R.drawable.ic_remote_keyboard_hide; break;
            case "display": id=R.drawable.ic_remote_display; break;
            case "desktop": id=R.drawable.ic_remote_desktop; break;
            case "windows": id=R.drawable.ic_remote_windows; break;
            case "audio": id=R.drawable.ic_remote_audio; break;
            case "audio_off": id=R.drawable.ic_remote_audio_off; break;
            case "eye": id=R.drawable.ic_remote_eye; break;
            case "eye_off": id=R.drawable.ic_remote_eye_off; break;
            case "mouse": id=R.drawable.ic_remote_mouse; break;
            case "exit": case "logout": id=R.drawable.ic_remote_exit; break;
            case "rotate": id=R.drawable.ic_remote_rotate; break;
            case "pip": id=R.drawable.ic_remote_pip; break;
            case "fullscreen": id=R.drawable.ic_remote_fullscreen; break;
            case "fullscreen_exit": id=R.drawable.ic_remote_fullscreen_exit; break;
            case "folder": id=R.drawable.ic_remote_folder; break;
            case "lock": id=R.drawable.ic_remote_lock; break;
            case "unlock": id=R.drawable.ic_remote_unlock; break;
            case "clipboard": id=R.drawable.ic_remote_clipboard; break;
            case "chart": id=R.drawable.ic_remote_chart; break;
            case "network": id=R.drawable.ic_remote_network; break;
            case "zoom": id=R.drawable.ic_remote_zoom; break;
            case "mic": id=R.drawable.ic_remote_mic; break;
            case "mic_off": id=R.drawable.ic_remote_mic_off; break;
            case "usb": id=R.drawable.ic_remote_usb; break;
            case "gamepad": id=R.drawable.ic_remote_gamepad; break;
            case "power": id=R.drawable.ic_remote_power; break;
            case "restart": id=R.drawable.ic_remote_restart; break;
            case "chevron": id=R.drawable.ic_remote_chevron; break;
            case "back": id=R.drawable.ic_remote_back; break;
            case "close": id=R.drawable.ic_remote_close; break;
            case "touch": id=R.drawable.ic_remote_touch; break;
            case "vibrate": id=R.drawable.ic_remote_vibrate; break;
            case "more": id=R.drawable.ic_remote_more; break;
            case "key": id=R.drawable.ic_remote_key; break;
            case "shield": id=R.drawable.ic_remote_shield; break;
            case "check": id=R.drawable.ic_remote_check; break;
            case "plus": id=R.drawable.ic_remote_plus; break;
            case "trash": id=R.drawable.ic_remote_trash; break;
            case "download": id=R.drawable.ic_remote_download; break;
            case "upload": id=R.drawable.ic_remote_upload; break;
            case "drag": id=R.drawable.ic_remote_drag; break;
            default: return null;
        }
        Drawable value=context.getDrawable(id);
        if(value!=null){value=value.mutate();value.setTint(color);}
        return value;
    }
}
