package cn.crossdesk.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.view.*;
import android.widget.*;
import java.util.function.IntConsumer;
import static cn.crossdesk.mobile.MobileUi.*;

/** Session overlay: right-edge shortcuts, translucent settings drawer and docked keyboard. */
@android.annotation.SuppressLint("ViewConstructor")
final class SessionControls extends FrameLayout {
    interface Actions {
        void disconnect(); void display(); void clipboard(); void key(int code);
        void chord(int code,int[] modifiers); void shortcut(int code); void text(String value); void mute(); void mouse();
        /** Toggles the virtual mouse bar and saves the choice for later sessions. */
        void virtualMouse();
        default boolean textEdit(int deletions,String value){return false;}
        void videoSettings(int field,int value);
        void retryVideoSettings();
        default void displayResolution(RemoteDisplayResolutions.Mode mode) { }
        void sendFile(); void saveFile(); void secureAttention();
        default void terminal() { }
        default void releasePhysicalKeys() { }
        default void togglePrivacy() { }
        default void mappedKey(int code,boolean down) { if(down)key(code); }
        default void mappedPointer(int flag,int wheel) { }
        default void systemAction(String operation,boolean enabled) { }
        default void streamBitrate(int megabits) { }
        default void sessionOption(String key,boolean value) { }
        default void sessionValue(String key,float value) { }
        default void rotateScreen() { }
        default void pictureInPicture() { }
        default void fullscreen() { }
        default void localControlsOpened() { }
    }
    private final MobileUi ui;
    private final Actions actions;
    private final FrameLayout orb, orbFace;
    private final LinearLayout waiting;
    private View shield;
    private LinearLayout menu;
    private final RemoteKeyboard keyboard;
    private final IntConsumer keyboardInsetChanged;
    private VirtualMouseBar mouseBar;
    private float mouseX = Float.NaN, mouseY = Float.NaN;
    private boolean mouseVisible = true, pictureInPicture;
    private ScrollView menuScroll;
    private final ViewTreeObserver.OnGlobalLayoutListener legacyKeyboardLayout=this::legacyKeyboardLayout;
    private void legacyKeyboardLayout(){
        if(android.os.Build.VERSION.SDK_INT>=30)return;
        android.graphics.Rect visible=new android.graphics.Rect();getWindowVisibleDisplayFrame(visible);
        int height=Math.max(0,getRootView().getHeight()-visible.bottom);
        keyboardInsets(height,height>ui.dp(80),0);
    }
    private TextView videoFeedback,resolutionButton,resolutionFeedback;
    private RemoteDisplayResolutions resolutions=new RemoteDisplayResolutions();
    private int resolutionDisplay;
    private android.app.AlertDialog resolutionDialog;
    private RemotePrivacyScreen privacy=new RemotePrivacyScreen();
    private final LinearLayout privacyNotice;
    private final TextView privacyNoticeText;
    private int videoBottom;
    private View privacyButton;
    private MobileUi.Icon privacyIcon;
    private TextView privacyFeedback,privacyCaption;
    private TextView transferLabel,saveFileButton;
    private String transferStatus="";
    private boolean hasReceivedFile;
    private String menuPage="controls";
    private RemoteNetworkStatistics.Snapshot network=new RemoteNetworkStatistics().snapshot(0);
    private RemoteVideoSettings settings=new RemoteVideoSettings(1);
    private RemoteVideoView frameRateView;
    private final java.util.List<SettingRow> settingRows=new java.util.ArrayList<>();
    private TextView[][] trafficCells;
    private LinearLayout[] trafficRows;
    private static final int CONNECTION_MODE = 4, LOCAL_ENDPOINT = 5, REMOTE_ENDPOINT = 6, ENCRYPTION = 7;
    private TextView[] networkDetails;
    private boolean endpointsExpanded;
    private View encryptionLock,encryptionOpen;
    private boolean muted,relative=true,orbPositioned,secureAttentionVisible;
    private static final int DRAWER=0xEE222329,TILE=0xFF55565E,TEXT=0xFFF7F7FA,MUTED_TEXT=0xFFB7B8C1,ACCENT=0xFF3B78FF;
    private final SharedPreferences sessionPreferences;
    private LinearLayout quickRail;
    private TextView networkOverlay;
    private final long connectedAt=android.os.SystemClock.elapsedRealtime();
    private String hostPlatform="unknown";
    private boolean optionsRestored;
    private final java.util.Set<String> systemOperations=new java.util.HashSet<>();
    private boolean bitrateSupported;
    private boolean touchSupported;
    private int bitrate;
    private boolean orbDragging, orbPressed, orbHovered, orbIdle;
    private float orbDragX, orbY;
    private final Runnable hideIdleOrb = () -> setOrbIdle(true);
    void extensionCapabilities(java.util.Set<String> operations,boolean streamSupported,int megabits){
        systemOperations.clear();systemOperations.addAll(operations);bitrateSupported=streamSupported;bitrate=megabits;
        if(menu!=null&&(menuPage.equals("system")||menuPage.equals("security")||menuPage.equals("video")))openMenu(menuPage);
    }
    private final RemoteKeyMappings keyMappings;
    private final RemoteKeyMappingPanel mappingPanel;
    SessionControls(Context context,MobileUi baseUi,IntConsumer keyboardInsetChanged,Actions actions){
        super(context);this.ui=new MobileUi(context,.83f);this.actions=actions;
        final MobileUi ui=this.ui;
        sessionPreferences=context.getSharedPreferences("remote_session_ui_v1",Context.MODE_PRIVATE);
        mouseVisible=option("virtualMouse",true);
        this.keyboardInsetChanged = keyboardInsetChanged;
        keyboard=new RemoteKeyboard(context,ui,actions,()->{requestLayout();positionMouse();});
        addView(keyboard,new LayoutParams(-1,ui.dp(44),Gravity.BOTTOM));
        keyMappings=new RemoteKeyMappings(context);mappingPanel=new RemoteKeyMappingPanel(context,ui,keyMappings,hostPlatform,actions,this::mappingChanged);
        addView(mappingPanel.createRuntimeOverlay(),new LayoutParams(-1,-1));
        // This container must remain transparent to remote touch outside its controls.
        waiting=ui.column();waiting.setMinimumWidth(ui.dp(200));waiting.setGravity(Gravity.CENTER);waiting.setPadding(ui.dp(20),ui.dp(20),ui.dp(20),ui.dp(20));waiting.setBackground(ui.background(0xB0202024,14));
        ProgressBar progress=new ProgressBar(context);progress.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Color.WHITE));waiting.addView(progress,ui.size(28,28));ui.gap(waiting,12);TextView message=ui.text(L10n.tr("等待远端画面…"),14,false);message.setTextColor(Color.WHITE);message.setGravity(Gravity.CENTER);waiting.addView(message);addView(waiting,new LayoutParams(-2,-2,Gravity.CENTER));
        networkOverlay=ui.text("",10,false);networkOverlay.setTextColor(0xBFFFFFFF);networkOverlay.setTypeface(android.graphics.Typeface.MONOSPACE);
        networkOverlay.setPadding(ui.dp(10),ui.dp(10),ui.dp(10),ui.dp(10));networkOverlay.setBackground(ui.background(0x22000000,0));
        addView(networkOverlay,new LayoutParams(-2,-2,Gravity.TOP|Gravity.START));
        quickRail=ui.column();quickRail.setGravity(Gravity.CENTER);quickRail.setBackgroundColor(0x55000000);
        quickRail.addView(railButton("controls","操作",()->{if(menu==null)openMenu("controls");else closeMenu();}),new LinearLayout.LayoutParams(-1,0,1));
        quickRail.addView(railButton("keyboard","键盘",()->{closeMenu();toggleKeyboard();}),new LinearLayout.LayoutParams(-1,0,1));
        quickRail.addView(railButton("display","显示桌面",()->desktopShortcut(false)),new LinearLayout.LayoutParams(-1,0,1));
        quickRail.addView(railButton("windows","显示所有窗口",()->desktopShortcut(true)),new LinearLayout.LayoutParams(-1,0,1));
        addView(quickRail,new LayoutParams(ui.dp(87),-1,Gravity.END));quickRail.setVisibility(option("hideToolbar",true)?GONE:VISIBLE);
        privacyNotice = ui.row();
        android.graphics.drawable.GradientDrawable noticeBackground = ui.background(0xF224262B, 14);
        noticeBackground.setStroke(ui.dp(1), 0xFF46494F);
        privacyNotice.setBackground(noticeBackground);
        privacyNotice.setPadding(ui.dp(14), 0, 0, 0);
        // Taps on the warning must not reach the remote desktop behind it.
        privacyNotice.setClickable(true);
        privacyNotice.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        privacyNoticeText = ui.text("", 14, false);
        privacyNotice.addView(ui.icon("eye", 0xFFFFC56D), ui.size(20, 20));
        privacyNoticeText.setTextColor(Color.WHITE);
        privacyNoticeText.setPadding(ui.dp(10), ui.dp(9), 0, ui.dp(9));
        privacyNoticeText.setMaxWidth(ui.dp(420));
        privacyNoticeText.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        privacyNotice.addView(privacyNoticeText, new LinearLayout.LayoutParams(0, -2, 1));
        ImageButton dismissNotice = new ImageButton(context, null, android.R.attr.borderlessButtonStyle);
        dismissNotice.setImageResource(android.R.drawable.ic_menu_close_clear_cancel);
        dismissNotice.setColorFilter(0xFFD4D6DA);
        dismissNotice.setScaleType(ImageView.ScaleType.FIT_CENTER);
        dismissNotice.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16));
        dismissNotice.setContentDescription(L10n.tr("知道了"));
        dismissNotice.setOnClickListener(v -> privacyNotice.setVisibility(GONE));
        privacyNotice.addView(dismissNotice, ui.size(48, 48));
        LayoutParams noticeLayout = new LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        noticeLayout.setMargins(ui.dp(12), 0, ui.dp(12), 0);
        privacyNotice.setVisibility(GONE);
        addView(privacyNotice, noticeLayout);
        FrameLayout operation=new FrameLayout(context);LinearLayout operationContent=railButton("controls","操作",()->{if(menu==null)openMenu("controls");else closeMenu();});
        operationContent.setOnClickListener(null);operationContent.setClickable(false);operationContent.setFocusable(false);
        // The face retracts at idle while the full button stays available for input.
        orbFace=new FrameLayout(context);orbFace.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        orbFace.addView(operationContent,new LayoutParams(-1,-1));operation.addView(orbFace,new LayoutParams(-1,-1));orb=operation;
        orb.setContentDescription(L10n.tr("展开远程控制菜单"));orb.setBackground(ui.background(0xB52C2D33,28));orb.setElevation(ui.dp(3));
        addView(orb,new LayoutParams(ui.dp(56),ui.dp(64)));
        drag(orb,orb,()->{if(menu==null)openMenu("controls");else closeMenu();});
        orbY = ui.dp(17);
        orb.setOnHoverListener((v, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_HOVER_ENTER ||
                    event.getActionMasked() == MotionEvent.ACTION_HOVER_EXIT) {
                orbHovered = event.getActionMasked() == MotionEvent.ACTION_HOVER_ENTER;
                updateOrbIdleTimer();
            }
            return false;
        });
        renderNetworkOverlay();
    }
    void setRelative(boolean value){relative=value;positionMouse();if(menu!=null&&(menuPage.equals("controls")||menuPage.equals("basic"))){final View current=menu;final String currentPage=menuPage;postDelayed(()->{if(menu==current)openMenu(currentPage);},220);}}
    void setTouchSupported(boolean supported){if(touchSupported==supported)return;touchSupported=supported;if(menu!=null&&menuPage.equals("controls"))openMenu("controls");}
    void setHostPlatform(String platform){
        hostPlatform=platform==null?"unknown":platform;
        keyboard.setPlatform(platform);mappingPanel.setPlatform(hostPlatform);
        boolean visible="windows".equals(platform);
        if(secureAttentionVisible==visible)return;
        secureAttentionVisible=visible;
        if(menu!=null&&menuPage.equals("controls"))openMenu("controls");
    }
    private NativeSession gameSession;
    private RemoteVideoView gameVideo;
    private GamePadView gamePad;
    private boolean gameActive;
    private SharedPreferences inputDefaults;

    void attachGamePad(NativeSession session, RemoteVideoView video, SharedPreferences defaults) {
        gameSession = session;
        gameVideo = video;
        inputDefaults = defaults;
        if (!session.isViewOnly() && defaults.getBoolean("gameMode", false)) setGameActive(true);
        refreshTouchCapability();
        video.setStreamFrameRate(settings.applied.frameRate);
    }
    private void toggleNativeTouch() {
        inputDefaults.edit().putBoolean("nativeTouch", !gameVideo.nativeTouchEnabled()).apply();
        refreshTouchCapability();
    }
    void refreshTouchCapability() {
        if (gameVideo == null) return;
        gameVideo.setNativeTouch(!gameSession.isViewOnly() && !gameActive && inputDefaults.getBoolean("nativeTouch", false));
        positionMouse();
        if (menu != null && menuPage.equals("controls")) openMenu("controls");
    }
    private void toggleViewOnly() {
        if (gameSession == null) return;
        boolean enable = !gameSession.isViewOnly();
        actions.releasePhysicalKeys();
        if (enable) closeMenu();
        closeKeyboard();
        cancelMouseInput();
        gameSession.setViewOnly(enable);
        setGameActive(!enable && inputDefaults.getBoolean("gameMode", false));
        refreshTouchCapability();
    }
    private void toggleGame() {
        closeMenu(); closeKeyboard(); cancelMouseInput();
        setGameActive(!gameActive);
        inputDefaults.edit().putBoolean("gameMode", gameActive).apply();
        refreshTouchCapability();
    }
    private void setGameActive(boolean active) {
        gameActive = active;
        gameVideo.setGameMode(gameActive);
        if (gamePad == null) {
            gamePad = new GamePadView(getContext(), gameSession);
            addView(gamePad, 0, new LayoutParams(-1, -1));
        }
        gamePad.setVisibility(gameActive && waiting.getVisibility() == GONE ? VISIBLE : GONE);
    }
    void attachMouseBar(FrameLayout safeArea, int controlsIndex, VirtualMouseBar bar) {
        mouseBar=bar;bar.onClose(this::positionMouse);
        // The bottom region moves the complete widget; X only collapses it.
        safeArea.addView(bar,controlsIndex,new FrameLayout.LayoutParams(bar.desiredWidth(),bar.desiredHeight(),Gravity.TOP|Gravity.LEFT));
        bar.setOnSizeChangedListener(()->{positionMouse();notifyMouseAnchor(false);});
        bar.setMovementListener((dx,dy)->{
            mouseX=bar.getTranslationX()+dx;mouseY=bar.getTranslationY()+dy;positionMouse();
            sessionPreferences.edit().putFloat("mouseX",bar.getTranslationX()/Math.max(1,getWidth())).putFloat("mouseY",bar.getTranslationY()/Math.max(1,getHeight())).apply();
            notifyMouseAnchor(!bar.isCollapsed(),dy);
        });
        bar.setVisibility(GONE);
    }
    void cancelMouseInput(){if(gameVideo!=null)gameVideo.releaseMouse();if(mouseBar!=null)mouseBar.cancelInput();if(mappingPanel!=null)mappingPanel.cancelInput();if(gameActive&&gamePad!=null)gamePad.release();}
    void setPictureInPicture(boolean value){
        pictureInPicture=value;
        if(value){cancelMouseInput();closeMenu();closeKeyboard();}
        setVisibility(value?GONE:VISIBLE);positionMouse();updateOrbIdleTimer();
    }
    private void toggleMouse(){cancelMouseInput();changeOption("virtualMouse",!mouseVisible);closeMenu();positionMouse();}
    /** The preference is owned by the activity so the settings page shares it. */
    void setVirtualMouseVisible(boolean value){if(mouseVisible==value)return;mouseVisible=value;positionMouse();}
    private void positionMouse(){
        if(mouseBar==null)return;
        // Ours' saved-position bar; game mode, native touch and PiP hide it temporarily.
        boolean visible=!pictureInPicture&&mouseVisible&&(!relative||option("showMouseButtons",true))
            &&!option("viewOnly",false)&&waiting.getVisibility()==GONE
            &&!gameActive&&!(gameVideo!=null&&gameVideo.nativeTouchEnabled());
        if(!visible){if(mouseBar.getVisibility()==VISIBLE)cancelMouseInput();mouseBar.setVisibility(GONE);notifyMouseAnchor(false);return;}
        float width=mouseBar.desiredWidth(),height=mouseBar.desiredHeight(),gap=ui.dp(6),margin=ui.dp(8);
        android.view.ViewGroup.LayoutParams size=mouseBar.getLayoutParams();if(size.width!=(int)width||size.height!=(int)height){size.width=(int)width;size.height=(int)height;mouseBar.setLayoutParams(size);}
        float x = Float.isNaN(mouseX) ? getWidth() - width - ui.dp(16) : mouseX;
        float y = Float.isNaN(mouseY) ? getHeight() - height - ui.dp(24) : mouseY;
        float maxY = getHeight() - height - margin;
        if (keyboard.isOpen() && keyboard.getHeight() > 0)
            maxY = Math.min(maxY, keyboard.getY() - height - gap);
        mouseBar.setTranslationX(bound(x,margin,getWidth()-width-margin));
        mouseBar.setTranslationY(bound(y,margin,maxY));
        mouseX=mouseBar.getTranslationX();mouseY=mouseBar.getTranslationY();
        mouseBar.setVisibility(VISIBLE);notifyMouseAnchor(false);
    }
    interface MouseAnchorListener {void changed(float x,float y,boolean visible,boolean send,float dy,float bottomClearance);}
    private MouseAnchorListener mouseAnchorListener;
    void setMouseAnchorListener(MouseAnchorListener listener){mouseAnchorListener=listener;notifyMouseAnchor(false);}
    private void notifyMouseAnchor(boolean send){notifyMouseAnchor(send,0);}
    private void notifyMouseAnchor(boolean send,float dy){
        if(mouseAnchorListener==null||mouseBar==null)return;
        int[] barLocation=new int[2],controlLocation=new int[2];mouseBar.getLocationOnScreen(barLocation);getLocationOnScreen(controlLocation);
        mouseAnchorListener.changed(barLocation[0]-controlLocation[0]+mouseBar.anchorX(),barLocation[1]-controlLocation[1]+mouseBar.anchorY(),mouseBar.getVisibility()==VISIBLE&&!mouseBar.isCollapsed(),send,dy,mouseBar.desiredHeight()+ui.dp(8));
    }
    void setMuted(boolean value){muted=value;if(menu!=null&&menuPage.equals("controls"))openMenu("controls");}
    void videoSize(int width,int height){waiting.setVisibility(GONE);if(gameActive)gamePad.setVisibility(VISIBLE);positionMouse();}
    void resetVideoStatistics(){statistics(new RemoteNetworkStatistics.Snapshot(network.report,0,0,0,Double.NaN,network.rtt,network.remoteEncoder,network.localDecoder));}
    void statistics(RemoteNetworkStatistics.Snapshot value){network=value;renderNetwork();renderNetworkOverlay();}
    void videoSettings(RemoteVideoSettings value){
        settings=value;
        if(gameVideo!=null)gameVideo.setStreamFrameRate(value.applied.frameRate);
        renderVideoSettings();
    }
    void displayResolutions(RemoteDisplayResolutions value,int display){resolutions=value;resolutionDisplay=display;renderResolutions();}
    void privacyScreen(RemotePrivacyScreen value){privacy=value;renderPrivacy();}
    void videoBottomChanged(int bottom) {
        if (bottom == videoBottom) return;
        videoBottom = bottom;
        positionPrivacyNotice();
    }

    private void positionPrivacyNotice() {
        if (privacyNotice.getVisibility() != VISIBLE || privacyNotice.getHeight() == 0) return;
        int gap = ui.dp(12);
        int limit = keyboard.isOpen() ? keyboard.getTop() : getHeight();
        int lowestTop = limit - privacyNotice.getHeight() - gap;
        // Use the letterbox below the video when available, or overlay its lower edge.
        float y = videoBottom > 0 ? Math.min(videoBottom + gap, lowestTop) : lowestTop;
        y = aboveOverlappingControl(y, mouseBar, gap);
        y = aboveOverlappingControl(y, orb, gap);
        privacyNotice.setY(Math.max(0, y));
    }

    private float aboveOverlappingControl(float y, View control, int gap) {
        if (control != null && control.getVisibility() == VISIBLE &&
                privacyNotice.getRight() > control.getX() && privacyNotice.getLeft() < control.getX() + control.getWidth() &&
                y + privacyNotice.getHeight() > control.getY() && y < control.getY() + control.getHeight()) {
            return control.getY() - privacyNotice.getHeight() - gap;
        }
        return y;
    }
    void fileStatus(String status,boolean received){transferStatus=status;hasReceivedFile=received;renderFileStatus();}
    private void renderFileStatus(){
        if(transferLabel!=null){transferLabel.setText(transferStatus);transferLabel.setVisibility(transferStatus.isEmpty()?GONE:VISIBLE);}
        if(saveFileButton!=null)saveFileButton.setVisibility(hasReceivedFile?VISIBLE:GONE);
    }
    private void closeMenu(){if(resolutionDialog!=null){resolutionDialog.dismiss();resolutionDialog=null;}resolutionButton=resolutionFeedback=null;if(menu!=null){removeView(menu);menu=null;menuScroll=null;}if(shield!=null){removeView(shield);shield=null;}videoFeedback=transferLabel=saveFileButton=null;privacyFeedback=privacyCaption=null;privacyButton=null;privacyIcon=null;trafficCells=null;trafficRows=null;networkDetails=null;encryptionLock=encryptionOpen=null;settingRows.clear();if(quickRail!=null)quickRail.setVisibility(option("hideToolbar",true)?GONE:VISIBLE);orb.setVisibility(VISIBLE);orb.setContentDescription(L10n.tr("展开远程控制菜单"));updateOrbIdleTimer();}
    private void openMenu(String page){
        cancelMouseInput();actions.localControlsOpened();closeMenu();menuPage=page;
        shield=new View(getContext());shield.setContentDescription(L10n.tr("关闭控制面板"));shield.setOnClickListener(v->closeMenu());
        addView(shield,new LayoutParams(-1,-1));
        menu=ui.column();menu.setPadding(ui.dp(16),0,ui.dp(16),ui.dp(14));menu.setBackgroundColor(DRAWER);menu.setClickable(true);menu.setElevation(ui.dp(8));
        LinearLayout header=ui.row();
        View back=darkIcon(page.equals("controls")?"close":"back",page.equals("controls")?"关闭控制面板":"返回操作",()->{if(page.equals("controls"))closeMenu();else openMenu("controls");});
        header.addView(back,ui.size(36,48));
        TextView title=darkText(pageTitle(page),16,true);title.setGravity(Gravity.CENTER);header.addView(title,new LinearLayout.LayoutParams(0,ui.dp(48),1));
        header.addView(new View(getContext()),ui.size(36,48));menu.addView(header);
        ScrollView scroll=new ScrollView(getContext());menuScroll=scroll;scroll.setFillViewport(false);scroll.setClipToPadding(false);scroll.setVerticalScrollBarEnabled(false);
        menu.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));LinearLayout body=ui.column();body.setPadding(0,ui.dp(6),0,0);scroll.addView(body);
        if(page.equals("controls"))controlsPage(body);
        else if(page.equals("network")){networkPage(body);tintNetwork(body);}
        else if(page.equals("video")){
            videoFeedback=darkText("",12,false);body.addView(videoFeedback);ui.gap(body,8);
            settingRows.add(new SettingRow(body,1,L10n.tr("画面采集帧率"),new String[]{"30 fps","60 fps","120 fps","144 fps"},new int[]{30,60,120,144}));ui.gap(body,16);
            settingRows.add(new SettingRow(body,0,L10n.tr("编码分辨率上限"),new String[]{"720P","1080P","4K"},new int[]{0,1,2}));ui.gap(body,8);
            TextView resolutionHint=darkText("保持1080P请选择1080P并使用画质优先；帧率优先或平衡会按网络降低编码分辨率。下方桌面分辨率是另一项设置。",11,false);resolutionHint.setTextColor(MUTED_TEXT);body.addView(resolutionHint);ui.gap(body,16);
            settingRows.add(new SettingRow(body,2,L10n.tr("画面偏好"),RemoteVideoSettings.preferences(),new int[]{0,1,2}));ui.gap(body,16);renderVideoSettings();
            LinearLayout bandwidth=card(body);
            if(bitrateSupported)navigationRow(bandwidth,"chart","自定义码率",bitrate==0?"自动（拥塞控制）":bitrate+" Mbps 上限",this::chooseBitrate);
            else unavailableRow(bandwidth,"chart","自定义码率","需要更新被控端以支持码率控制。");ui.gap(body,18);
            sectionLabel(body,"多显示屏管理");LinearLayout displays=card(body);
            navigationRow(displays,"display","显示器","选择远端显示器",actions::display);
            resolutionButton=darkText("",14,false);resolutionButton.setGravity(Gravity.CENTER_VERTICAL);resolutionButton.setPadding(ui.dp(14),0,ui.dp(14),0);resolutionButton.setOnClickListener(v->chooseResolution());displays.addView(resolutionButton,ui.size(-1,52));
            resolutionFeedback=darkText("",12,false);resolutionFeedback.setPadding(ui.dp(14),0,ui.dp(14),ui.dp(10));resolutionFeedback.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);displays.addView(resolutionFeedback);renderResolutions();
            ui.gap(body,16);LinearLayout layout=card(body);navigationRow(layout,"zoom","画面缩放",Math.round(value("viewportScale",1f)*100)+"%",()->{
                String[] labels={"适应屏幕（100%）","125%","150%","200%","300%"};float[] scales={1f,1.25f,1.5f,2f,3f};
                new android.app.AlertDialog.Builder(getContext()).setTitle("画面缩放").setItems(labels,(d,index)->{changeValue("viewportScale",scales[index]);openMenu("video");}).setNegativeButton("取消",null).show();
            });divider(layout);toggleRow(layout,"display","自适应防遮挡","画面避开摄像头和屏幕开孔。","avoidCutout",true);divider(layout);toggleRow(layout,"zoom","双指缩放","仅鼠标指针模式本地缩放；平板触控手势发送至远端。","pinchZoom",true);
        }else if(page.equals("basic"))basicPage(body);
        else if(page.equals("other"))otherPage(body);
        else if(page.equals("security"))securityPage(body);
        else if(page.equals("peripherals"))peripheralsPage(body);
        else if(page.equals("more"))morePage(body);
        else if(page.equals("system"))systemPage(body);
        addView(menu,new LayoutParams(panelWidth(getWidth()),panelHeight(getHeight())));quickRail.setVisibility(VISIBLE);quickRail.bringToFront();orb.setVisibility(GONE);
        requestLayout();
    }
    private boolean option(String key,boolean fallback){return sessionPreferences.getBoolean(key,fallback);}
    private float value(String key,float fallback){return sessionPreferences.getFloat(key,fallback);}
    private void changeOption(String key,boolean checked){
        sessionPreferences.edit().putBoolean(key,checked).apply();
        if(key.equals("virtualMouse"))mouseVisible=checked;
        actions.sessionOption(key,checked);mappingPanel.refreshAppearance();positionMouse();renderNetworkOverlay();
    }
    private void changeValue(String key,float selected){sessionPreferences.edit().putFloat(key,selected).apply();actions.sessionValue(key,selected);mappingPanel.refreshAppearance();}
    private TextView darkText(String text,int size,boolean bold){TextView view=ui.text(L10n.tr(text),size,bold);view.setTextColor(TEXT);return view;}
    private View darkIcon(String name,String description,Runnable action){
        FrameLayout button=new FrameLayout(getContext());button.addView(ui.icon(name,TEXT),new LayoutParams(ui.dp(21),ui.dp(21),Gravity.CENTER));
        button.setContentDescription(L10n.tr(description));button.setClickable(true);button.setFocusable(true);button.setOnClickListener(v->{feedback(v);action.run();});return button;
    }
    private LinearLayout railButton(String icon,String caption,Runnable action){
        LinearLayout button=ui.column();button.setGravity(Gravity.CENTER);button.setPadding(ui.dp(4),ui.dp(8),ui.dp(4),ui.dp(8));
        button.addView(new ControlIcon(getContext(),icon),ui.size(23,23));ui.gap(button,5);TextView label=darkText(caption,10,false);label.setGravity(Gravity.CENTER);label.setMaxLines(2);button.addView(label);
        button.setContentDescription(L10n.tr(caption));button.setClickable(true);button.setFocusable(true);button.setOnClickListener(v->{feedback(v);action.run();});return button;
    }
    private void feedback(View view){if(option("haptic",true))view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);}
    private void desktopShortcut(boolean all){
        closeMenu();
        if(hostPlatform.equals("windows"))actions.chord(all?0x09:0x44,new int[]{0x5B});
        else Toast.makeText(getContext(),L10n.tr("当前远端系统不提供此快捷操作"),Toast.LENGTH_SHORT).show();
    }
    private String pageTitle(String page){
        switch(page){case "controls":return "操作";case "video":return "显示";case "security":return "安全";case "peripherals":return "外设";case "more":return "更多";case "basic":return "基本设置";case "other":return "其他设置";case "system":return "系统快捷操作";default:return "网络状态";}
    }
    private void sectionLabel(LinearLayout body,String title){TextView label=darkText(title,12,false);label.setTextColor(MUTED_TEXT);label.setPadding(0,ui.dp(2),0,ui.dp(8));body.addView(label);}
    private LinearLayout card(LinearLayout body){LinearLayout group=ui.column();group.setBackground(ui.background(TILE,12));body.addView(group,new LinearLayout.LayoutParams(-1,-2));return group;}
    private void divider(LinearLayout group){View line=new View(getContext());line.setBackgroundColor(0x20FFFFFF);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,ui.dp(.5f));p.setMargins(ui.dp(14),0,ui.dp(14),0);group.addView(line,p);}
    private LinearLayout settingRow(LinearLayout group,String icon,String title,String hint){
        LinearLayout row=ui.row();row.setGravity(Gravity.CENTER_VERTICAL);row.setMinimumHeight(ui.dp(hint.isEmpty()?52:70));row.setPadding(ui.dp(14),ui.dp(12),ui.dp(14),ui.dp(12));
        if(!icon.isEmpty()){row.addView(new ControlIcon(getContext(),icon),ui.size(22,22));View gap=new View(getContext());row.addView(gap,ui.size(12,1));}
        // Only this column may shrink: trailing controls always receive an explicit width.
        LinearLayout labels=ui.column();labels.setMinimumWidth(0);TextView heading=darkText(title,14,false);heading.setMinWidth(0);labels.addView(heading,new LinearLayout.LayoutParams(-1,-2));
        if(!hint.isEmpty()){ui.gap(labels,5);TextView detail=darkText(hint,11,false);detail.setMinWidth(0);detail.setTextColor(MUTED_TEXT);detail.setLineSpacing(ui.dp(2),1f);labels.addView(detail,new LinearLayout.LayoutParams(-1,-2));}
        LinearLayout.LayoutParams textParams=new LinearLayout.LayoutParams(0,-2,1);textParams.setMarginEnd(ui.dp(12));row.addView(labels,textParams);group.addView(row,new LinearLayout.LayoutParams(-1,-2));return row;
    }
    /** Theme-independent switch: full thumb bounds, shared colors and native checked semantics. */
    private final class SessionToggle extends CompoundButton {
        private final android.graphics.Paint paint=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF track=new android.graphics.RectF();
        SessionToggle(String title,boolean checked){
            super(SessionControls.this.getContext());setButtonDrawable((android.graphics.drawable.Drawable)null);setBackground(null);setPadding(0,0,0,0);
            setMinWidth(0);setMinHeight(0);setContentDescription(L10n.tr(title));setFocusable(true);setClickable(true);setChecked(checked);
        }
        @Override protected void onMeasure(int widthSpec,int heightSpec){
            int touch=Math.round(48*getResources().getDisplayMetrics().density);
            setMeasuredDimension(resolveSize(Math.max(ui.dp(56),touch),widthSpec),resolveSize(Math.max(ui.dp(48),touch),heightSpec));
        }
        @Override public CharSequence getAccessibilityClassName(){return Switch.class.getName();}
        @Override protected void drawableStateChanged(){super.drawableStateChanged();invalidate();}
        @Override protected void onDraw(android.graphics.Canvas canvas){
            float width=Math.min(ui.dp(44),getWidth()-ui.dp(4)),height=Math.min(ui.dp(26),getHeight()-ui.dp(4));
            float left=(getWidth()-width)/2f,top=(getHeight()-height)/2f;
            track.set(left,top,left+width,top+height);paint.setStyle(android.graphics.Paint.Style.FILL);paint.setColor(isChecked()?ACCENT:0xFF353740);
            paint.setAlpha(isEnabled()?255:110);canvas.drawRoundRect(track,height/2f,height/2f,paint);
            boolean right=isChecked()!=(getLayoutDirection()==LAYOUT_DIRECTION_RTL);
            float radius=Math.max(0,height/2f-ui.dp(3));float center=right?track.right-height/2f:track.left+height/2f;
            paint.setColor(isPressed()?0xFFE2E7F2:Color.WHITE);paint.setAlpha(isEnabled()?255:150);canvas.drawCircle(center,track.centerY(),radius,paint);
            if(isFocused()){paint.setStyle(android.graphics.Paint.Style.STROKE);paint.setStrokeWidth(ui.dp(2));paint.setColor(TEXT);paint.setAlpha(255);canvas.drawRoundRect(track,height/2f,height/2f,paint);}
        }
    }
    private void addToggle(LinearLayout row,SessionToggle toggle){
        int touch=Math.round(48*getResources().getDisplayMetrics().density);
        row.addView(toggle,new LinearLayout.LayoutParams(Math.max(ui.dp(56),touch),Math.max(ui.dp(48),touch)));
        row.setOnClickListener(v->toggle.performClick());
    }
    private void toggleRow(LinearLayout group,String icon,String title,String hint,String key,boolean fallback){
        LinearLayout row=settingRow(group,icon,title,hint);SessionToggle toggle=new SessionToggle(title,option(key,fallback));addToggle(row,toggle);
        toggle.setOnCheckedChangeListener((button,checked)->{feedback(button);changeOption(key,checked);});
    }
    private void unavailableRow(LinearLayout group,String icon,String title,String hint){
        LinearLayout row=settingRow(group,icon,title,hint);TextView unavailable=darkText("暂不支持",10,false);unavailable.setTextColor(MUTED_TEXT);unavailable.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);row.addView(unavailable,new LinearLayout.LayoutParams(ui.dp(64),-2));row.setAlpha(.62f);
    }
    private void navigationRow(LinearLayout group,String icon,String title,String detail,Runnable action){
        LinearLayout row=settingRow(group,icon,title,detail);FrameLayout trailing=new FrameLayout(getContext());trailing.addView(new ControlIcon(getContext(),"chevron"),new FrameLayout.LayoutParams(ui.dp(14),ui.dp(18),Gravity.END|Gravity.CENTER_VERTICAL));row.addView(trailing,ui.size(28,24));
        row.setClickable(true);row.setFocusable(true);row.setContentDescription(L10n.tr(title));row.setOnClickListener(v->{feedback(v);action.run();});
    }
    private void sliderRow(LinearLayout group,String title,String key,float min,float max,float fallback,String unit){
        LinearLayout section=ui.column();section.setPadding(ui.dp(14),ui.dp(12),ui.dp(14),ui.dp(10));group.addView(section);
        LinearLayout heading=ui.row();heading.addView(darkText(title,14,false),new LinearLayout.LayoutParams(0,-2,1));TextView amount=darkText("",12,false);amount.setTextColor(MUTED_TEXT);heading.addView(amount);section.addView(heading);
        float current=bound(value(key,fallback),min,max);amount.setText(Math.round(current*100)+unit);
        SeekBar slider=new SeekBar(getContext());slider.setMax(100);slider.setProgress(Math.round((current-min)*100/(max-min)));slider.setProgressTintList(android.content.res.ColorStateList.valueOf(ACCENT));slider.setThumbTintList(android.content.res.ColorStateList.valueOf(Color.WHITE));slider.setContentDescription(L10n.tr(title));section.addView(slider,ui.size(-1,36));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar bar,int progress,boolean user){float selected=min+(max-min)*progress/100f;amount.setText(Math.round(selected*100)+unit);if(user)changeValue(key,selected);}
            public void onStartTrackingTouch(SeekBar bar){} public void onStopTrackingTouch(SeekBar bar){}
        });
    }
    private View choice(String[] labels,int selected,IntConsumer changed){
        SegmentedControl track=new SegmentedControl(ui,labels,selected,true,index->{feedback(this);changed.accept(index);});
        track.remoteTrack(ui);
        for(int i=0;i<track.getChildCount();i++)track.getChildAt(i).setLayoutParams(new LinearLayout.LayoutParams(0,ui.dp(42),1));
        return track;
    }
    private void controlsPage(LinearLayout body){
        HorizontalScrollView quickScroll=new HorizontalScrollView(getContext());quickScroll.setHorizontalScrollBarEnabled(false);LinearLayout quick=ui.row();quickScroll.addView(quick);body.addView(quickScroll);String[] names={"退出远控","旋转屏幕","声音","仅观看","小窗模式","全屏窗口"};String[] icons={"exit","rotate","audio","eye","pip","fullscreen"};
        Runnable[] clicks={()->{closeMenu();closeKeyboard();actions.disconnect();},()->{closeMenu();actions.rotateScreen();},actions::mute,()->{changeOption("viewOnly",!option("viewOnly",false));openMenu("controls");},()->{closeMenu();actions.pictureInPicture();},()->{closeMenu();actions.fullscreen();}};
        for(int i=0;i<names.length;i++){final int index=i;LinearLayout tile=railButton(icons[i],names[i],clicks[index]);boolean active=i==2&&!muted||i==3&&option("viewOnly",false);tile.setBackground(ui.background(active?ACCENT:TILE,11));LinearLayout.LayoutParams p=ui.size(64,64);if(i>0)p.setMarginStart(ui.dp(9));quick.addView(tile,p);}
        ui.gap(body,18);sectionLabel(body,"操作");LinearLayout map=card(body);mappingToggle(map);
        ui.gap(body,14);LinearLayout input=card(body);View mode=choice(new String[]{"屏幕触控","鼠标指针"},relative?1:0,index->{if(relative!=(index==1))actions.mouse();});LinearLayout.LayoutParams modeParams=new LinearLayout.LayoutParams(-1,-2);modeParams.setMargins(ui.dp(4),ui.dp(4),ui.dp(4),ui.dp(4));input.addView(mode,modeParams);
        if(relative)toggleRow(input,"mouse","显示鼠标按键","","showMouseButtons",true);
        else{if(touchSupported)toggleRow(input,"touch","平板触控模式","双指手势发送至远端。","tabletTouch",true);else unavailableRow(input,"touch","平板触控模式","需要被控端多点触控协议支持。");divider(input);toggleRow(input,"mouse","虚拟鼠标","显示可拖动的鼠标按键栏。","virtualMouse",true);}
        ui.gap(body,14);LinearLayout pages=card(body);navigationRow(pages,"display","显示","帧率、画质与显示器",()->openMenu("video"));divider(pages);navigationRow(pages,"lock","安全","隐私屏与剪贴板",()->openMenu("security"));divider(pages);navigationRow(pages,"usb","外设","键盘、鼠标与麦克风",()->openMenu("peripherals"));divider(pages);navigationRow(pages,"more","更多","文件传输、网络与界面设置",()->openMenu("more"));
        ui.gap(body,14);LinearLayout basic=card(body);navigationRow(basic,"sliders","基本设置","鼠标、触控区域与灵敏度",()->openMenu("basic"));divider(basic);navigationRow(basic,"windows","系统快捷操作","",()->openMenu("system"));
    }
    private void basicPage(LinearLayout body){
        sectionLabel(body,"基本设置");LinearLayout input=card(body);input.addView(choice(new String[]{"绝对鼠标","相对鼠标"},relative?1:0,index->{if(relative!=(index==1))actions.mouse();}));
        divider(input);navigationRow(input,"touch","触控区域",option("rightHalfTouch",false)?"右半屏":"全屏",()->{changeOption("rightHalfTouch",!option("rightHalfTouch",false));openMenu("basic");});divider(input);
        sliderRow(input,"X 轴灵敏度","sensitivityX",.25f,3f,1f,"%");divider(input);sliderRow(input,"Y 轴灵敏度","sensitivityY",.25f,3f,1f,"%");
        ui.gap(body,18);sectionLabel(body,"按键隐藏");LinearLayout hide=card(body);toggleRow(hide,"eye","自动隐藏虚拟按键","收起操作面板后自动淡化映射按键。","autoHideKeys",true);
        ui.gap(body,18);sectionLabel(body,"其他设置");LinearLayout other=card(body);toggleRow(other,"touch","禁用画面点击","保留键盘与虚拟鼠标操作，避免画面误触。","disableClicks",false);
    }
    private void otherPage(LinearLayout body){
        sectionLabel(body,"基本设置");LinearLayout basic=card(body);sliderRow(basic,"按键透明度","keyOpacity",.15f,1f,.75f,"%");divider(basic);sliderRow(basic,"按键大小","keyScale",.6f,1.6f,1f,"%");divider(basic);toggleRow(basic,"zoom","双指缩放","允许双指缩放和拖动画面。","pinchZoom",true);
        ui.gap(body,18);sectionLabel(body,"操作反馈");LinearLayout response=card(body);toggleRow(response,"vibrate","点击按键时振动","","haptic",true);
    }
    private void chooseBitrate(){
        LinearLayout box=ui.column();box.setPadding(ui.dp(16),ui.dp(8),ui.dp(16),ui.dp(8));TextView amount=ui.text(bitrate==0?"自动":bitrate+" Mbps",14,false);box.addView(amount);
        SeekBar slider=new SeekBar(getContext());slider.setMax(100);slider.setProgress(bitrate);box.addView(slider,ui.size(-1,48));slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onProgressChanged(SeekBar bar,int progress,boolean user){amount.setText(progress==0?"自动":progress+" Mbps 上限");}public void onStartTrackingTouch(SeekBar bar){}public void onStopTrackingTouch(SeekBar bar){}});
        new android.app.AlertDialog.Builder(getContext()).setTitle("自定义码率").setMessage("设置视频码率上限，实际码率由画面复杂度和网络决定。0 为自动。").setView(box).setNegativeButton("取消",null).setPositiveButton("应用",(d,w)->actions.streamBitrate(slider.getProgress())).show();
    }
    private void systemToggle(LinearLayout group,String icon,String title,String hint,String operation){
        LinearLayout row=settingRow(group,icon,title,hint);SessionToggle toggle=new SessionToggle(title,option(operation,false));addToggle(row,toggle);
        // This is only a request: keep the confirmed state until the system-action ack arrives.
        toggle.setOnClickListener(v->{feedback(v);actions.systemAction(operation,toggle.isChecked());toggle.setChecked(option(operation,false));});
    }
    private void securityPage(LinearLayout body){
        LinearLayout group=card(body);unavailableRow(group,"lock","自动解锁被控端","尚未实现安全凭据登录流程。");divider(group);
        if(systemOperations.contains("lock_on_disconnect"))systemToggle(group,"lock","远控结束后锁屏","使用被控端最后连接断开安全策略。","lock_on_disconnect");else unavailableRow(group,"lock","远控结束后锁屏","需新版 Windows 被控端支持。");divider(group);
        if(systemOperations.contains("speaker_mute"))systemToggle(group,"audio","被控端静音运行","静音电脑扬声器，断开时恢复原状态。","speaker_mute");else unavailableRow(group,"audio","被控端静音运行","需新版 Windows 被控端支持。");
        ui.gap(body,14);LinearLayout local=card(body);navigationRow(local,"clipboard","剪贴板","手动发送或接收剪贴板文字",actions::clipboard);divider(local);toggleRow(local,"clipboard","同步剪贴板","在应用前台时同步文字；不会后台读取。","clipboardSync",false);
        if(privacy.desktopAvailable){
            divider(local);LinearLayout row=settingRow(local,"eye","被控端防窥模式","");privacyButton=row;
            privacyIcon=ui.icon("eye",TEXT);row.removeViewAt(0);row.addView(privacyIcon,0,ui.size(22,22));
            // Status belongs below the title, not in an unbounded competing right-hand column.
            LinearLayout labels=(LinearLayout)row.getChildAt(2);ui.gap(labels,5);privacyCaption=darkText("",11,false);privacyCaption.setTextColor(MUTED_TEXT);labels.addView(privacyCaption,new LinearLayout.LayoutParams(-1,-2));
            row.addView(new ControlIcon(getContext(),"chevron"),ui.size(28,18));row.setFocusable(true);row.setOnClickListener(v->{feedback(v);actions.togglePrivacy();});
            privacyFeedback=darkText("",11,false);privacyFeedback.setPadding(ui.dp(14),0,ui.dp(14),ui.dp(12));local.addView(privacyFeedback);renderPrivacy();
        }
    }
    private void peripheralsPage(LinearLayout body){
        LinearLayout group=card(body);unavailableRow(group,"gamepad","手柄","当前移动端尚未接入手柄输入。");divider(group);navigationRow(group,"keyboard","键盘","打开手机键盘或电脑键盘",()->{closeMenu();toggleKeyboard();});divider(group);navigationRow(group,"mouse","鼠标","显示或收起虚拟鼠标",()->{toggleMouse();openMenu("peripherals");});
        ui.gap(body,14);LinearLayout mic=card(body);unavailableRow(mic,"mic","麦克风","当前协议不提供麦克风转发。");
    }
    private void morePage(LinearLayout body){
        LinearLayout terminalCard=card(body);navigationRow(terminalCard,"terminal","远程终端","在独立后台连接中打开终端",()->{closeMenu();actions.terminal();});
        ui.gap(body,14);LinearLayout files=card(body);navigationRow(files,"folder","文件传输","发送本机文件到远端",actions::sendFile);saveFileButton=darkText("保存收到的文件",14,false);saveFileButton.setPadding(ui.dp(14),0,ui.dp(14),0);saveFileButton.setGravity(Gravity.CENTER_VERTICAL);saveFileButton.setOnClickListener(v->actions.saveFile());files.addView(saveFileButton,ui.size(-1,48));transferLabel=darkText("",11,false);transferLabel.setPadding(ui.dp(14),0,ui.dp(14),ui.dp(10));files.addView(transferLabel);renderFileStatus();
        ui.gap(body,14);LinearLayout networkCard=card(body);navigationRow(networkCard,"chart","网络状态",RemoteNetworkStatistics.latency(network.rtt),()->openMenu("network"));divider(networkCard);toggleRow(networkCard,"chart","显示网络信息","在远控画面左上方显示实际连接统计。","networkOverlay",true);
        ui.gap(body,14);LinearLayout window=card(body);navigationRow(window,"pip","小窗模式","",()->{closeMenu();actions.pictureInPicture();});divider(window);toggleRow(window,"eye","自动隐藏工具栏","收起面板后仅保留右上方操作入口。","hideToolbar",true);divider(window);navigationRow(window,"sliders","其他设置","按键外观、缩放和振动",()->openMenu("other"));divider(window);navigationRow(window,"keyboard","操控方案","选择或编辑本地按键映射",()->openMappingPage(false));
    }
    private void systemPage(LinearLayout body){
        LinearLayout group=card(body);navigationRow(group,"display","显示桌面","",()->desktopShortcut(false));divider(group);navigationRow(group,"windows","显示所有窗口","",()->desktopShortcut(true));divider(group);
        if(secureAttentionVisible){navigationRow(group,"lock","Ctrl + Alt + Del","由远端安全服务执行",actions::secureAttention);divider(group);navigationRow(group,"chart","任务管理器","Ctrl + Shift + Esc",()->actions.chord(0x1B,new int[]{0x11,0x10}));divider(group);}
        String[] operations={"lock","reboot","shutdown"},names={"锁定桌面","重启电脑","关机"},icons={"lock","rotate","power"};
        for(int i=0;i<operations.length;i++){final String operation=operations[i];if(i>0)divider(group);if(systemOperations.contains(operation))navigationRow(group,icons[i],names[i],"执行前需要再次确认",()->actions.systemAction(operation,true));else unavailableRow(group,icons[i],names[i],"需新版被控端支持。");}
    }
    private void tintNetwork(View view){
        if(view instanceof TextView){TextView text=(TextView)view;text.setTextColor(TEXT);}
        if(view instanceof android.view.ViewGroup){android.view.ViewGroup group=(android.view.ViewGroup)view;for(int i=0;i<group.getChildCount();i++)tintNetwork(group.getChildAt(i));}
    }
    private void renderNetworkOverlay(){
        if(networkOverlay==null)return;networkOverlay.setVisibility(option("networkOverlay",true)?VISIBLE:GONE);
        long elapsed=(android.os.SystemClock.elapsedRealtime()-connectedAt)/1000;String elapsedText=String.format(java.util.Locale.ROOT,"%02d:%02d:%02d",elapsed/3600,(elapsed/60)%60,elapsed%60);
        RemoteNetworkStatistics.Traffic traffic=network.report==null?null:network.report.traffic[3];
        networkOverlay.setText(elapsedText+"\n"+network.mode()+"\n"+network.fps+" fps\n"+RemoteNetworkStatistics.bitrate(traffic==null?-1:traffic.inbound)+"\n"+RemoteNetworkStatistics.latency(network.rtt)+"\n"+RemoteNetworkStatistics.loss(traffic==null?Double.NaN:traffic.loss)+" loss\n"+network.resolution());
    }
    private void restoreOptions(){
        if(optionsRestored)return;optionsRestored=true;
        String[] keys={"viewOnly","virtualMouse","showMouseButtons","pinchZoom","avoidCutout","disableClicks","autoHideKeys","haptic","networkOverlay","rightHalfTouch","clipboardSync"};
        boolean[] defaults={false,true,true,true,true,false,true,true,true,false,false};for(int i=0;i<keys.length;i++)actions.sessionOption(keys[i],option(keys[i],defaults[i]));
        String[] floats={"sensitivityX","sensitivityY","keyOpacity","keyScale","cameraSensitivity","viewportScale"};float[] values={1f,1f,.75f,1f,1f,1f};for(int i=0;i<floats.length;i++)actions.sessionValue(floats[i],value(floats[i],values[i]));
    }
    private void mappingToggle(LinearLayout group){
        mappingPanel.mappingToggle(group);
        if(keyMappings.sessionEnabled()){divider(group);navigationRow(group,"keyboard","切换操控方案",keyMappings.current(hostPlatform).name,()->openMappingPage(false));divider(group);navigationRow(group,"sliders","编辑当前方案","",()->openMappingPage(true));divider(group);navigationRow(group,"more","其他设置","按键外观与操作反馈",()->openMenu("other"));}
    }
    boolean hasLocalPage(){return menu!=null||mappingPanel.isPageOpen();}
    private void openMappingPage(boolean edit){actions.localControlsOpened();closeMenu();closeKeyboard();mappingPanel.openMappingPage(edit);mappingPanel.bringToFront();mappingChanged();}
    private void mappingChanged(){
        if(mappingPanel==null)return;boolean pageOpen=mappingPanel.isPageOpen();
        if(quickRail!=null)quickRail.setVisibility(pageOpen||menu==null&&option("hideToolbar",true)?GONE:VISIBLE);if(orb!=null)orb.setVisibility(pageOpen?GONE:VISIBLE);
        if(pageOpen)mappingPanel.bringToFront();else{if(menu!=null&&menuPage.equals("controls"))openMenu("controls");if(quickRail!=null)quickRail.bringToFront();if(orb!=null)orb.bringToFront();}
    }
    boolean closePanel(){
        if(mappingPanel.closePage()){mappingChanged();return true;}
        if(menu==null)return false;if(!menuPage.equals("controls"))openMenu("controls");else closeMenu();return true;
    }
    private void renderPrivacy(){
        if(menu!=null&&menuPage.equals("security")&&(privacyButton!=null)!=privacy.desktopAvailable){openMenu("security");return;}
        long now=android.os.SystemClock.elapsedRealtime();privacy.tick(now);
        String warning = privacy.sessionWarning(now);
        // Acknowledging a warning hides it until the privacy state changes.
        if (!android.text.TextUtils.equals(privacyNoticeText.getText(), warning)) {
            privacyNotice.setVisibility(warning.isEmpty() ? GONE : VISIBLE);
            privacyNoticeText.setText(warning);
        }
        if (privacyFeedback != null) {
            String feedback = privacy.feedback(now);
            if (!android.text.TextUtils.equals(privacyFeedback.getText(), feedback)) privacyFeedback.setText(feedback);
            privacyFeedback.setVisibility(feedback.isEmpty() ? GONE : VISIBLE);
        }
        if(privacyButton==null)return;
        boolean enabled=privacy.enabled(now);String action=privacy.active()?L10n.tr("关闭隐私屏"):L10n.tr("开启隐私屏");
        privacyIcon.setName(enabled?"eye_off":"eye");
        privacyCaption.setText(privacy.buttonTitle(now));
        privacyButton.setSelected(enabled);
        privacyButton.setContentDescription(action+"，"+privacy.status(now));
        privacyButton.setEnabled(privacy.canToggle(now));privacyButton.setAlpha(privacyButton.isEnabled()?1f:.45f);
    }
    private final class SettingRow {
        final int field;final int[] values;final SegmentedControl group;
        SettingRow(LinearLayout body,int field,String title,String[] labels,int[] values){
            this.field=field;this.values=values;
            TextView label=darkText(title,12,false);label.setTextColor(MUTED_TEXT);body.addView(label);ui.gap(body,7);
            group=new SegmentedControl(ui,labels,selectionIndex(),settings.supported,index->actions.videoSettings(field,values[index]));
            group.remoteTrack(ui);body.addView(group);
            for(int i=0;i<labels.length;i++){
                TextView button=(TextView)group.getChildAt(i);button.setTextSize(11);button.setMinHeight(ui.dp(48));button.setSingleLine();button.setAutoSizeTextTypeUniformWithConfiguration(9,11,1,android.util.TypedValue.COMPLEX_UNIT_SP);button.setContentDescription(title+"，"+labels[i]);
                button.setLayoutParams(new LinearLayout.LayoutParams(0,ui.dp(48),1));
            }
        }
        int selectionIndex(){
            if (!settings.pending && settings.appliedRequestId < 0) return -1;
            int selected=field==0?settings.selection.quality:field==1?settings.selection.frameRate:settings.selection.preference;
            for(int i=0;i<values.length;i++)if(values[i]==selected)return i;return 0;
        }
        void render(){group.setSelection(selectionIndex());group.setOptionsEnabled(settings.supported);if(field==1)for(int i=0;i<values.length;i++)group.getChildAt(i).setVisibility(values[i]<=60||settings.highFrameRate?VISIBLE:GONE);}
    }
    private void renderResolutions(){
        if(resolutionButton==null)return;
        RemoteDisplayResolutions.Display display=resolutions.display(resolutionDisplay);
        boolean enabled=(gameSession == null || !gameSession.isViewOnly()) && display!=null&&!display.modes.isEmpty()&&!resolutions.pending;
        resolutionButton.setText(display==null?L10n.tr("设备不支持"):display.current.label()+" ▾");
        resolutionButton.setEnabled(enabled);resolutionButton.setAlpha(enabled?1f:.45f);
        String feedback=resolutions.feedback();resolutionFeedback.setText(feedback);resolutionFeedback.setVisibility(feedback.isEmpty()?GONE:VISIBLE);
    }
    private void chooseResolution(){
        RemoteDisplayResolutions.Display display=resolutions.display(resolutionDisplay);
        if(display==null||resolutions.pending||display.modes.isEmpty())return;
        String[] labels=new String[display.modes.size()];int selected=-1;
        for(int i=0;i<labels.length;i++){labels[i]=display.modes.get(i).label();if(display.current.same(display.modes.get(i)))selected=i;}
        resolutionDialog=new android.app.AlertDialog.Builder(getContext()).setTitle(L10n.tr("被控端分辨率"))
            .setSingleChoiceItems(labels,selected,(dialog,index)->{
                dialog.dismiss();resolutionDialog=null;
                RemoteDisplayResolutions.Display current=resolutions.display(resolutionDisplay);
                if(current!=null&&current.id==display.id&&current.key.equals(display.key))actions.displayResolution(display.modes.get(index));
            }).setNegativeButton(L10n.tr("取消"),null).show();
    }
    void attachFrameRateView(RemoteVideoView view){frameRateView=view;if(frameRateView!=null)frameRateView.setStreamFrameRate(settings.applied.frameRate);}
    private void renderVideoSettings(){
        if(frameRateView!=null)frameRateView.setStreamFrameRate(settings.applied.frameRate);
        if(videoFeedback!=null){String feedback=settings.feedback();videoFeedback.setText(feedback);videoFeedback.setEnabled(settings.failed);videoFeedback.setTextColor(settings.failed?BLUE:SECONDARY);videoFeedback.setVisibility(feedback.isEmpty()?GONE:VISIBLE);}
        for(SettingRow row:settingRows)row.render();
    }
    private void networkPage(LinearLayout body){
        endpointsExpanded = false;
        trafficCells=new TextView[4][3];trafficRows=new LinearLayout[4];String[] names={L10n.tr("视频"),L10n.tr("音频"),L10n.tr("数据"),L10n.tr("合计")};
        LinearLayout heading=trafficRow(body,"",new TextView[3],false);((TextView)heading.getChildAt(1)).setText(L10n.tr("接收"));((TextView)heading.getChildAt(2)).setText(L10n.tr("发送"));((TextView)heading.getChildAt(3)).setText(L10n.tr("丢包率"));
        for(int i=0;i<heading.getChildCount();i++)((TextView)heading.getChildAt(i)).setTextColor(SECONDARY);
        for(int i=0;i<4;i++)trafficRows[i]=trafficRow(body,names[i],trafficCells[i],i==3);
        ui.gap(body,10);ui.divider(body);ui.gap(body,10);
        String[] titles={L10n.tr("帧率"),L10n.tr("分辨率"),L10n.tr("画面延时"),L10n.tr("连接延时（RTT）"),L10n.tr("连接方式"),L10n.tr("本端地址"),L10n.tr("对端地址"),L10n.tr("媒体加密"),L10n.tr("被控端编码器"),L10n.tr("控制端解码器")};networkDetails=new TextView[titles.length];
        for(int i=0;i<titles.length;i++){LinearLayout row=ui.row();
            boolean longValue=i>=LOCAL_ENDPOINT && i!=ENCRYPTION;
            TextView title=ui.text(titles[i],12,false);title.setTextColor(SECONDARY);row.addView(title,longValue?new LinearLayout.LayoutParams(-2,-2):new LinearLayout.LayoutParams(0,-2,1));
            if(i==ENCRYPTION){encryptionLock=ui.icon("lock",GREEN);encryptionOpen=ui.icon("unlock",SECONDARY);for(View icon:new View[]{encryptionLock,encryptionOpen}){LinearLayout.LayoutParams p=ui.size(14,14);p.rightMargin=ui.dp(4);row.addView(icon,p);}}
            TextView value=ui.text("—",12,false);value.setFontFeatureSettings("tnum");
            if(longValue){value.setGravity(Gravity.END);value.setSingleLine();value.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);value.setMarqueeRepeatLimit(-1);value.setSelected(true);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-2,1);p.leftMargin=ui.dp(8);row.addView(value,p);}else row.addView(value);
            if(i==CONNECTION_MODE) {
                row.setOnClickListener(v -> { endpointsExpanded=!endpointsExpanded; renderNetwork(); });
            }
            networkDetails[i]=value;
            LinearLayout.LayoutParams layout=new LinearLayout.LayoutParams(-1,-2);
            if(i>0)layout.topMargin=ui.dp(7);
            body.addView(row,layout);
        }
        renderNetwork();
    }
    private LinearLayout trafficRow(LinearLayout body,String title,TextView[] cells,boolean total){
        LinearLayout row=ui.row();row.setPadding(ui.dp(4),ui.dp(5),ui.dp(4),ui.dp(5));body.addView(row);if(total)row.setBackground(ui.background(0x122E7ADB,5));
        TextView label=ui.text(title,11,total);row.addView(label,ui.size(28,-2));
        for(int i=0;i<3;i++){TextView cell=ui.text("—",11,total);cell.setGravity(Gravity.END);cell.setSingleLine();cell.setFontFeatureSettings("tnum");cell.setAutoSizeTextTypeUniformWithConfiguration(8,11,1,android.util.TypedValue.COMPLEX_UNIT_SP);
            LinearLayout.LayoutParams p=i==2?ui.size(46,16):new LinearLayout.LayoutParams(0,ui.dp(16),1);p.leftMargin=ui.dp(4);row.addView(cell,p);cells[i]=cell;}
        return row;
    }
    private void renderNetwork(){
        if(trafficCells==null)return;
        String[] names={L10n.tr("视频"),L10n.tr("音频"),L10n.tr("数据"),L10n.tr("合计")};
        for(int i=0;i<4;i++){
            RemoteNetworkStatistics.Traffic traffic=network.report==null?null:network.report.traffic[i];
            String in=RemoteNetworkStatistics.bitrate(traffic==null?-1:traffic.inbound),out=RemoteNetworkStatistics.bitrate(traffic==null?-1:traffic.outbound),loss=RemoteNetworkStatistics.loss(traffic==null?Double.NaN:traffic.loss);
            trafficCells[i][0].setText(in);trafficCells[i][1].setText(out);trafficCells[i][2].setText(loss);trafficRows[i].setContentDescription(L10n.format("{0}，接收 {1}，发送 {2}，丢包率 {3}",names[i],in,out,loss));
        }
        boolean direct=network.report!=null && network.report.mode==0
                && !network.report.localEndpoint.isEmpty() && !network.report.remoteEndpoint.isEmpty();
        if(!direct) endpointsExpanded=false;
        View modeRow=(View)networkDetails[CONNECTION_MODE].getParent();
        modeRow.setClickable(direct);
        modeRow.setFocusable(direct);
        String mode=network.mode();
        if(direct) mode+=endpointsExpanded?"  ▾":"  ▸";
        String[] values={network.fps+" FPS",network.resolution(),RemoteNetworkStatistics.latency(network.latency),
                RemoteNetworkStatistics.latency(network.rtt),mode,direct?network.report.localEndpoint:"",
                direct?network.report.remoteEndpoint:"",network.report==null?"—":network.report.srtp?L10n.tr("SRTP 已启用"):L10n.tr("未启用"),
                network.remoteEncoder.isEmpty()?"—":network.remoteEncoder,network.localDecoder.isEmpty()?"—":network.localDecoder};
        for(int i=LOCAL_ENDPOINT;i<=REMOTE_ENDPOINT;i++)
            ((View)networkDetails[i].getParent()).setVisibility(endpointsExpanded?VISIBLE:GONE);
        // Reassigning identical text every statistics tick restarts the marquee.
        for(int i=0;i<values.length;i++)if(!android.text.TextUtils.equals(networkDetails[i].getText(),values[i]))networkDetails[i].setText(values[i]);
        networkDetails[CONNECTION_MODE].setTextColor(direct?0xFF8CB3FF:TEXT);
        networkDetails[ENCRYPTION].setTextColor(network.report!=null&&network.report.srtp?0xFF76E0AB:MUTED_TEXT);
        encryptionLock.setVisibility(network.report!=null&&network.report.srtp?VISIBLE:GONE);encryptionOpen.setVisibility(network.report!=null&&!network.report.srtp?VISIBLE:GONE);
    }
    private int controlColumns(){return getMeasuredWidth()>getMeasuredHeight()?4:3;}
    private int panelWidth(int width){return Math.max(1,Math.min(Math.max(1,width-ui.dp(87)),ui.dp(344)));}
    private int panelHeight(int height){return Math.max(1,height);}
    private void positionMenu(){if(menu==null)return;menu.setX(Math.max(0,getWidth()-ui.dp(87)-menu.getWidth()));menu.setY(0);}
    // Ours keeps free orb positioning persisted as orbX/orbY. Drag updates route
    // through layoutOrb, and the idle animation fades the face toward the nearest edge.
    private void layoutOrb() {
        orb.setX(bound(orbDragX,ui.dp(8),Math.max(ui.dp(8),getWidth()-orb.getWidth()-ui.dp(8))));
        orb.setY(bound(orbY,ui.dp(8),Math.max(ui.dp(8),getHeight()-orb.getHeight()-ui.dp(8))));
    }
    private void setOrbIdle(boolean idle) {
        if (orbIdle == idle) return;
        orbIdle = idle;
        if (orbFace == null) return;
        float halfWidth = orb.getWidth() / 2f;
        boolean dockedLeft = orb.getX() + orb.getWidth() / 2f < getWidth() / 2f;
        orbFace.animate().translationX(idle ? (dockedLeft ? -halfWidth : halfWidth) : 0)
                .alpha(idle ? 0.5f : 1f).setDuration(160)
                .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
    }
    private void updateOrbIdleTimer() {
        removeCallbacks(hideIdleOrb);
        if (isAttachedToWindow() && hasWindowFocus() && !pictureInPicture &&
                menu == null && !orbPressed && !orbHovered) {
            if (!orbIdle) postDelayed(hideIdleOrb, 3000);
        } else {
            setOrbIdle(false);
        }
    }
    private void finishOrbTouch() {
        orbDragging = false;
        orbPressed = false;
        updateOrbIdleTimer();
    }
    boolean closeKeyboard(){return keyboard.close();}
    void resetKeyboardContext(){keyboard.resetContext();}
    void keyboardInsets(int height,boolean visible,int navigation){keyboard.updateInsets(height,visible,navigation);}
    private void toggleKeyboard(){keyboard.bringToFront();keyboard.toggle();}
    @android.annotation.SuppressLint("ClickableViewAccessibility") // Tap dispatches performClick; dragging is an additional action.
    private void drag(View handle,View target,Runnable tap){
        if (tap != null) handle.setOnClickListener(v -> tap.run());
        final int orbDragThreshold = Math.max(ui.dp(10), ViewConfiguration.get(getContext()).getScaledTouchSlop());
        handle.setOnTouchListener(new View.OnTouchListener() {
            float startX, startY, originX, originY;
            boolean moved;
            int pointer = -1;

            private void updateDrag(MotionEvent event, int index) {
                // Indexed raw coordinates require API 29. Both handles use translation only.
                float rawX = event.getRawX() + (event.getX(index) - event.getX());
                float rawY = event.getRawY() + (event.getY(index) - event.getY());
                float dx = rawX - startX, dy = rawY - startY;
                double distance = Math.hypot(dx, dy);
                if (target == orb) {
                    if (!orbPressed || (!moved && distance < orbDragThreshold)) return;
                    orbDragging = true;
                    orbDragX = originX + dx;
                    orbY = bound(originY + dy, ui.dp(8), getHeight() - orb.getHeight() - ui.dp(8));
                    if (menu != null) closeMenu();
                    layoutOrb();
                } else {
                    if (!moved && distance <= ui.dp(4)) return;
                    gameVideo.moveMouseBar(dx, dy);
                    startX = rawX; startY = rawY;
                }
                moved = true;
                positionPrivacyNotice();
            }

            @Override public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        if (target == orb) {
                            cancelMouseInput();
                            orbPressed = true;
                            updateOrbIdleTimer();
                            originX = orb.getX(); originY = orb.getY();
                        }
                        pointer = event.getPointerId(0);
                        startX = event.getRawX(); startY = event.getRawY();
                        moved = false;
                        break;
                    case MotionEvent.ACTION_MOVE:
                        int index = event.findPointerIndex(pointer);
                        if (index >= 0) updateDrag(event, index);
                        break;
                    case MotionEvent.ACTION_POINTER_UP:
                    case MotionEvent.ACTION_UP:
                        if (event.getPointerId(event.getActionIndex()) == pointer) {
                            if (target == orb) updateDrag(event, event.getActionIndex());
                            if (!moved && tap != null && (target != orb || orbPressed)) v.performClick();
                            if(moved&&target==orb){float availableX=Math.max(1,getWidth()-orb.getWidth()),availableY=Math.max(1,getHeight()-orb.getHeight());sessionPreferences.edit().putFloat("orbX",orb.getX()/availableX).putFloat("orbY",orb.getY()/availableY).apply();}
                            if(moved&&target!=orb){sessionPreferences.edit().putFloat("mouseX",mouseX/Math.max(1,getWidth())).putFloat("mouseY",mouseY/Math.max(1,getHeight())).apply();}
                            if (target == orb) finishOrbTouch();
                            pointer = -1;
                        }
                        break;
                    case MotionEvent.ACTION_CANCEL:
                        if (target == orb) finishOrbTouch();
                        pointer = -1;
                        break;
                }
                return true;
            }
        });
    }
    void constrainPanels(){
        cancelMouseInput();
        orb.setX(bound(orb.getX(),ui.dp(8),getWidth()-orb.getWidth()-ui.dp(8)));orb.setY(bound(orb.getY(),ui.dp(8),getHeight()-orb.getHeight()-ui.dp(8)));
        if(menu!=null||keyboard.isOpen())requestLayout();
        positionMouse();
    }
    @Override protected void onMeasure(int widthSpec,int heightSpec){
        super.onMeasure(widthSpec,heightSpec);
        boolean resized=false;
        if(menu!=null){
            // Use this traversal's viewport, including rotation/inset changes, before drawing.
            ViewGroup.LayoutParams p=menu.getLayoutParams();int width=panelWidth(getMeasuredWidth()),height=panelHeight(getMeasuredHeight());
            // panelHeight performed an unconstrained measurement; always
            // measure again with the final cap, even when it did not change.
            p.width=width;p.height=height;resized=true;
        }
        if(keyboard.isOpen()){
            LayoutParams p=(LayoutParams)keyboard.getLayoutParams();
            int height=keyboard.preferredHeight(),inset=keyboard.bottomInset();
            if(p.height!=height||p.bottomMargin!=inset){p.height=height;p.bottomMargin=inset;resized=true;}
        }
        if(resized)super.onMeasure(widthSpec,heightSpec);
    }
    @Override protected void onLayout(boolean changed,int left,int top,int right,int bottom){
        super.onLayout(changed,left,top,right,bottom);
        keyboardInsetChanged.accept(keyboard.isOpen() ? getHeight() - keyboard.getTop() : 0);
        if(!orbPositioned&&getWidth()>0&&getHeight()>0){
            orb.setX(sessionPreferences.contains("orbX")?value("orbX",1f)*Math.max(0,getWidth()-orb.getWidth()):getWidth()-ui.dp(72));
            orb.setY(sessionPreferences.contains("orbY")?value("orbY",0f)*Math.max(0,getHeight()-orb.getHeight()):ui.dp(12));
            if(sessionPreferences.contains("mouseX"))mouseX=value("mouseX",1f)*getWidth();if(sessionPreferences.contains("mouseY"))mouseY=value("mouseY",1f)*getHeight();orbPositioned=true;
        }
        orb.setX(bound(orb.getX(),ui.dp(8),getWidth()-orb.getWidth()-ui.dp(8)));orb.setY(bound(orb.getY(),ui.dp(8),getHeight()-orb.getHeight()-ui.dp(8)));
        // New/rebuilt menus have real dimensions now; position them in the same frame.
        positionMenu();
        positionMouse();
        positionPrivacyNotice();
    }
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused) { orbHovered = false; finishOrbTouch(); }
        else updateOrbIdleTimer();
    }
    @Override protected void onAttachedToWindow(){super.onAttachedToWindow();if(android.os.Build.VERSION.SDK_INT<30)getViewTreeObserver().addOnGlobalLayoutListener(legacyKeyboardLayout);updateOrbIdleTimer();post(this::restoreOptions);}
    @Override protected void onDetachedFromWindow(){removeCallbacks(hideIdleOrb);getViewTreeObserver().removeOnGlobalLayoutListener(legacyKeyboardLayout);cancelMouseInput();super.onDetachedFromWindow();}
    @Override protected void onSizeChanged(int width,int height,int oldWidth,int oldHeight){super.onSizeChanged(width,height,oldWidth,oldHeight);orbPositioned=false;post(this::constrainPanels);}
    /** Licensed catalog vectors selected against the UU remote-session references. */
    private final class ControlIcon extends android.widget.ImageView {
        ControlIcon(Context context,String name){
            super(context);setImageDrawable(RemoteControlIcons.drawable(context,name,TEXT));
            setScaleType(ScaleType.FIT_CENTER);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
    }
    private static float bound(float value,float min,float max){return Math.max(min,Math.min(value,Math.max(min,max)));}
}
