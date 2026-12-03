package cn.crossdesk.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.ClipboardManager;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.hardware.input.InputManager;
import android.os.Bundle;
import android.text.*;
import android.text.method.PasswordTransformationMethod;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static cn.crossdesk.mobile.MobileUi.*;

public final class MainActivity extends Activity implements NativeSession.Listener {
    // One origin serves the web client, the account API and the signaling
    // WebSocket, so a single certificate covers every Android client.
    static final String DEFAULT_HOST="desk.xinjianya.top";
    static final int DEFAULT_PORT=443;
    private MobileUi ui;
    private PageHost pageHost;
    private AboutPages aboutPages;
    private AppUpdateChecker appUpdates;
    private View settingsUpdateDot, aboutUpdateDot, settingsUpdateButton, aboutUpdateRow;
    private TextView aboutUpdateLabel;
    private boolean navigatingBack;
    private FrameLayout canvas, safeArea;
    private LinearLayout root;
    private EditText remote;
    private TextView status, signalBadge, identitySummary;
    private AnnouncementInbox announcementInbox;
    private AnnouncementView announcementView;
    private TextView announcementBadge;
    private View announcementRefresh;
    private String announcementServer="";
    private static final String MOUSE_BAR_FOLLOWS_POINTER = "mouseBarFollowsPointer";
    private static final String FIXED_PICTURE = "fixedPicture";
    private static final String RIGHT_CTRL_AS_WIN = "rightCtrlAsWin", ALT_CAPS_AS_ALT_TAB = "altCapsAsAltTab";
    private final java.util.Set<Integer> pressed=new java.util.HashSet<>();
    private SharedPreferences preferences, sessionPreferences;
    private RecentConnections history;
    private final RecentConnectionPresence recentPresence=new RecentConnectionPresence();
    private LinearLayout recentGrid;
    private TextView recentCount, recentFilterButton;
    private String recentFilter, recentFilterServer;
    private int recentColumns=2;
    private AccountApi account;
    private AccountPage accountPage;
    private TabBar tabBar;
    private FrameLayout tabBody;
    private int tabIndex;
    private LinearLayout devicesList, highlightRecent;
    private boolean onlineExpanded=true, offlineExpanded=true;
    private boolean incomingTransferRequested;
    private final java.util.HashMap<Long,String> pendingQuickAppOps=new java.util.HashMap<>();
    private final java.util.HashMap<Long,AccountApi.Device> pendingQuickCatalogDevices=new java.util.HashMap<>();
    private String quickCatalogWaitingDevice="",quickCatalogWaitingAppId="";
    private boolean quickCatalogWaitingLaunch;
    private Runnable quickCatalogReadyCheck;
    private static final String[] DEVICE_TOOL_IDS={"file","restart","shutdown","terminal","wake","watch"};
    private static final String[] DEVICE_TOOL_NAMES={"文件传输","重启","关机","终端","远程开机","观看模式"};
    private static final String[] DEVICE_TOOL_ICONS={"transfer","restart","power","terminal","wake","video"};
    private static final String[] DEFAULT_DEVICE_TOOL_ORDER={"file","restart","shutdown","terminal","wake","watch"};
    private static final int DEVICE_TOOL_SHORTCUTS=3;
    private boolean deviceToolEditing;
    private ImageView detailPreview;
    private LinearLayout deviceToolsList;
    private LinearLayout deviceHomePage;
    private final java.util.ArrayList<View> renderedDeviceToolRows=new java.util.ArrayList<>();
    private String activeDeviceToolsId="",pendingDeviceAction="",deviceToolOrderDraft="";
    private boolean pendingDeviceViewOnly;
    private float dragToolStartRawY,dragToolOffset,dragToolPitch;
    private int dragToolInitialSource=-1,dragToolTarget=-1,dragToolStartIndex=-1;
    private String dragToolStartOrder="";
    private int bottomInset;
    private boolean announcedSelf;
    // Brief app switches/share sheets should not repeat DNS, TLS and login.
    private final Runnable idleSignalStop=()->{if(!this.foreground&&this.session==null)stopSignaling();};
    private final Runnable presenceTick=new Runnable(){public void run(){
        if(!recentPresence.isConnected())return;
        recentPresence.maintain(android.os.SystemClock.elapsedRealtime());
        mainHandler.postDelayed(this,1000);
    }};
    private RemotePreviewStore previews;
    private RemotePreviewStore.Capture previewCapture;
    private boolean previewCopying,updatingPreviewSwitch;
    private int previewAttempts;
    private Switch previewSwitch;
    private TextView clearPreviewsButton,previewCleanupError;
    private AlertDialog previewDialog;
    private final java.util.List<Runnable> previewCards=new java.util.ArrayList<>();
    private final Runnable previewChanged=this::renderPreviews;
    private NativeSession session, signaling;
    private final android.net.ConnectivityManager.NetworkCallback signalingNetwork =
        new android.net.ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(android.net.Network network) {
                runOnUiThread(() -> verifySignaling());
            }
        };
    private void verifySignaling() {
        if (signaling != null) signaling.verifySignaling();
        if (session != null && session != signaling) session.verifySignaling();
    }
    private String signalingServer="", localIdentity="", signalError="";
    private int signalState=-1;
    private boolean foreground, resumed;
    private boolean pictureInPictureUi;
    private boolean enteredPictureInPicture;
    private BackgroundSession backgroundSession;
    private boolean pendingTerminal;
    private void promptTerminal(String id){promptConnection(id,true);}
    private void terminalScreen(){
        if(pendingTransferConnection){pendingTransferConnection=false;installRoot("terminal-transfer",false);showTransferPage(detailDevice);return;}
        installRoot("terminal",true);
        backAction=()->{if(detailDevice!=null)showTerminalSessions(detailDevice);else home("");};
        FrameLayout header=new FrameLayout(this);header.setBackgroundColor(0xFF000000);root.addView(header,ui.size(-1,62));
        View back=ui.iconButton("back",L10n.tr("返回"),this::navigateBack);FrameLayout.LayoutParams backLp=new FrameLayout.LayoutParams(dp(48),dp(48),Gravity.START|Gravity.CENTER_VERTICAL);header.addView(back,backLp);
        TextView title=ui.text(currentTerminalSessionName,20,true);title.setGravity(Gravity.CENTER);title.setTextColor(Color.WHITE);header.addView(title,new FrameLayout.LayoutParams(-1,-1));
        LinearLayout right=new LinearLayout(this);right.setGravity(Gravity.CENTER_VERTICAL);
        ImageView stream=ui.glyph("video",0xFFE8EAED);stream.setPadding(dp(6),dp(6),dp(6),dp(6));right.addView(stream,ui.size(38,38));
        View more=ui.iconButton("more_vertical",L10n.tr("更多操作"),this::showTerminalActions);right.addView(more,ui.size(40,40));
        FrameLayout.LayoutParams rightLp=new FrameLayout.LayoutParams(-2,-2,Gravity.END|Gravity.CENTER_VERTICAL);rightLp.rightMargin=dp(4);header.addView(right,rightLp);
        View terminalBody=new TerminalView(this,session.terminal,()->end(""));
        root.addView(terminalBody,new LinearLayout.LayoutParams(-1,0,1));
    }
    private void showTerminalActions(){
        new AlertDialog.Builder(this).setItems(new String[]{L10n.tr("重命名"),L10n.tr("终止会话")},(d,which)->{
            if(which==1){new AlertDialog.Builder(this).setTitle(L10n.tr("终止会话？")).setNegativeButton(L10n.tr("取消"),null).setPositiveButton(L10n.tr("终止会话"),(dialog,button)->end("")).show();return;}
            EditText field=field(L10n.tr("会话名称"),InputType.TYPE_CLASS_TEXT);field.setText(currentTerminalSessionName);
            new AlertDialog.Builder(this).setTitle(L10n.tr("重命名")).setView(field).setNegativeButton(L10n.tr("取消"),null).setPositiveButton(L10n.tr("保存"),(dialog,button)->{String value=field.getText().toString().trim();if(!value.isEmpty()){currentTerminalSessionName=value;if(page.equals("terminal"))terminalScreen();}}).show();
        }).show();
    }
    private void showTerminalSessions(AccountApi.Device device){
        currentTerminalSessionName="session1";
        boolean connected=ready&&session!=null&&session.toolOnly&&connectedRemote.equals(device.id);
        LinearLayout page=column();installRoot("terminal-list",false);
        backAction=()->showDevicePage(device);
        FrameLayout header=new FrameLayout(this);root.addView(header,ui.size(-1,66));
        View close=ui.iconButton("close",L10n.tr("关闭"),()->showDevicePage(device));FrameLayout.LayoutParams closeLp=new FrameLayout.LayoutParams(dp(48),dp(48),Gravity.START|Gravity.CENTER_VERTICAL);header.addView(close,closeLp);
        TextView title=ui.text(device.displayName(),21,true);title.setGravity(Gravity.CENTER);header.addView(title,new FrameLayout.LayoutParams(-1,-1));
        View create=headerAction(connected?L10n.tr("打开会话"):L10n.tr("创建会话"),()->{currentTerminalSessionName="session1";if(connected)terminalScreen();else promptTerminal(device.id);});FrameLayout.LayoutParams createLp=new FrameLayout.LayoutParams(dp(110),dp(48),Gravity.END|Gravity.CENTER_VERTICAL);header.addView(create,createLp);
        page.setPadding(dp(14),dp(8),dp(14),0);root.addView(page,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout card=column();ui.card(card,MobileUi.RADIUS_CARD);card.setPadding(dp(16),dp(14),dp(10),dp(16));
        LinearLayout session=row();TextView sessionName=ui.text(currentTerminalSessionName,16,false);sessionName.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));session.addView(sessionName,new LinearLayout.LayoutParams(0,-2,1));View menu=ui.iconButton("more_vertical",L10n.tr("会话操作"),()->showTerminalActions());session.addView(menu,ui.size(40,40));card.addView(session);
        TextView date=ui.text(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",java.util.Locale.getDefault()).format(new java.util.Date()),13,false);date.setTextColor(SECONDARY);card.addView(date);
        card.setClickable(true);card.setFocusable(true);card.setOnClickListener(v->{currentTerminalSessionName="session1";if(connected)terminalScreen();else promptTerminal(device.id);});page.addView(card,new LinearLayout.LayoutParams(-1,-2));
    }
    private int videoWidth,videoHeight;
    private final RemotePictureInPicture pictureInPicture=new RemotePictureInPicture();
    private RemoteVideoView video;
    private RemoteOrientation remoteOrientation;
    private SessionControls controls;
    private Dialog passwordDialog, progressDialog, privacyDialog;
    private AlertDialog disconnectDialog;
    private AlertDialog connectionDialog;
    private String pendingConnectionMessage="";
    private AlertDialog remoteUpdateDialog;
    private AlertDialog privacyUnlockDialog;
    private RemoteVersionCheck remoteVersionCheck;
    private String host, connectedRemote="", hostPlatform="", remoteClipboard="", pendingPassword="", page="home";
    private int port,selectedDisplay;
    private JSONArray displays=new JSONArray();
    private boolean muted,ready,rememberPassword,sessionAutoLandscape,fullscreen=true,manualSessionOrientation;
    private boolean remoteServiceAvailable,displayRestored,systemStateRequested;
    private static final int PICK_FILE=41,SAVE_FILE=42,PICK_MEDIA=43;
    private static final class TransferRecord { String name;double progress;boolean sending;java.io.File file;TransferRecord(String n,double p,boolean s,java.io.File f){name=n;progress=p;sending=s;file=f;} }
    private final ArrayList<TransferRecord> transferRecords=new ArrayList<>();
    private final boolean[] transferGroupsExpanded={true,false,true};
    private LinearLayout transferContent;
    private AccountApi.Device detailDevice;
    private String currentTerminalSessionName="session1",pendingTransferPickerKind="";
    private boolean terminalSessionListExpanded=true,pendingTransferConnection;

    private NativeSession documentSession;
    private java.io.File receivedFile,documentToSave;
    private final Runnable documentTimeout=()->{if(documentSession!=null&&!foreground)end(L10n.tr("文件选择已超时，会话已结束"));};
    private RemoteVideoSettings videoSettings=new RemoteVideoSettings(1);
    private SharedPreferences sessionDefaults;
    private final android.os.Handler mainHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable videoSettingsTimeout;
    private RemoteDisplayResolutions displayResolutions=new RemoteDisplayResolutions();
    private Runnable displayResolutionTimeout;
    private final RemotePhysicalKeyboard physicalKeyboard = new RemotePhysicalKeyboard((code, down) -> {
        if (session != null) session.key(code, down);
    });
    private final InputManager.InputDeviceListener inputDevices = new InputManager.InputDeviceListener() {
        @Override public void onInputDeviceAdded(int id) {}
        @Override public void onInputDeviceChanged(int id) {}
        @Override public void onInputDeviceRemoved(int id) {
            physicalKeyboard.releaseDevice(id);
            if (video != null) video.inputDeviceRemoved(id);
        }
    };
    private Runnable backAction;
    private String lastSyncedClipboard="";
    private RemoteStreamSettings streamSettings=new RemoteStreamSettings();
    private long extensionRequest=100000;
    private java.util.Map<Long,String> pendingSystemActions=new java.util.HashMap<>();
    private java.util.Map<Long,Boolean> pendingSystemValues=new java.util.HashMap<>();
    private java.util.Set<String> systemOperations=new java.util.HashSet<>();
    private Runnable streamTimeout;
    private final ClipboardManager.OnPrimaryClipChangedListener clipboardListener=this::syncLocalClipboard;
    private void syncLocalClipboard(){
        if(!ready||session==null||session.viewOnly()||!foreground||!hasWindowFocus()||!sessionPreferences.getBoolean("clipboardSync",false))return;
        try{
            ClipData clip=getSystemService(ClipboardManager.class).getPrimaryClip();
            if(clip==null||clip.getItemCount()==0||clip.getItemAt(0).getText()==null)return;
            String value=clip.getItemAt(0).getText().toString();
            byte[] bytes=value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            if(value.isEmpty()||value.equals(lastSyncedClipboard)||value.indexOf('\0')>=0||bytes.length>NativeSession.MAX_CLIPBOARD_BYTES)return;
            lastSyncedClipboard=value;session.sendClipboard(bytes);
        }catch(SecurityException ignored){}
    }

    @Override public void onCreate(Bundle state){
        super.onCreate(state);ui=new MobileUi(this,.88f);history=new RecentConnections(this);remoteOrientation=new RemoteOrientation(this);
        getSystemService(InputManager.class).registerInputDeviceListener(inputDevices, null);
        getSystemService(android.net.ConnectivityManager.class).registerDefaultNetworkCallback(signalingNetwork);
        pageHost=new PageHost(this);setContentView(pageHost);
        preferences=getSharedPreferences("settings",MODE_PRIVATE);sessionPreferences=getSharedPreferences("remote_session_ui_v1",MODE_PRIVATE);fullscreen=sessionPreferences.getBoolean("fullscreen",true);host=preferences.getString("host",DEFAULT_HOST);port=preferences.getInt("port",DEFAULT_PORT);
        if(host.equals("api.crossdesk.cn")||host.equals("desk.xinjianya.top/ws")){host=DEFAULT_HOST;port=DEFAULT_PORT;preferences.edit().putString("host",host).putInt("port",port).apply();}
        physicalKeyboard.setRightCtrlAsWin(preferences.getBoolean(RIGHT_CTRL_AS_WIN, false));
        physicalKeyboard.setAltCapsAsAltTab(preferences.getBoolean(ALT_CAPS_AS_ALT_TAB, false));
        account=new AccountApi(this);accountPage=new AccountPage(this,ui,()->home(""),account,this::accountChanged);
        recentPresence.sender=ids->{if(signaling!=null&&!signaling.isClosed())signaling.presenceRequest(ids);};
        recentPresence.changed=this::renderRecentConnections;
        sessionDefaults = preferences;
        remoteVersionCheck=new RemoteVersionCheck(this::showRemoteUpdate);
        appUpdates=new AppUpdateChecker(applicationVersion(),this::renderAppUpdates);
        previews=RemotePreviewStore.get(this);previews.addListener(previewChanged);previews.enforceConsent();
        announcementInbox=new AnnouncementInbox(new java.io.File(getNoBackupFilesDir(),"AnnouncementReads"));
        announcementInbox.sender=(request,id)->{if(signaling!=null&&!signaling.isClosed())signaling.announcementRequest(request,id);else announcementInbox.failed(id);};
        announcementInbox.changed=this::renderAnnouncements;
        getSystemService(ClipboardManager.class).addPrimaryClipChangedListener(clipboardListener);
        if(android.os.Build.VERSION.SDK_INT>=33)getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,this::back);
        home("");
        mainHandler.post(this::showLastCrash);
    }
    /** The previous run died: show what killed it instead of hiding it in a log file. */
    private void showLastCrash(){
        try{
            java.io.File dir=getExternalFilesDir(null);if(dir==null)return;
            java.io.File file=new java.io.File(dir,"crash.txt");if(!file.isFile())return;
            String text=new String(java.nio.file.Files.readAllBytes(file.toPath()),java.nio.charset.StandardCharsets.UTF_8);
            file.delete();if(text.trim().isEmpty())return;
            TextView body=ui.text(text,11,false);body.setTypeface(Typeface.MONOSPACE);body.setTextIsSelectable(true);
            body.setPadding(dp(18),dp(10),dp(18),dp(10));
            ScrollView scroll=new ScrollView(this);scroll.addView(body);
            new AlertDialog.Builder(this).setTitle(L10n.tr("上次运行崩溃了")).setView(scroll)
                .setPositiveButton(L10n.tr("复制并关闭"),(dialog,which)->{
                    try{((ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("CrossDesk",text));}catch(Exception ignored){}
                }).show();
        }catch(Exception ignored){}
    }
    private int dp(float value){return ui.dp(value);}
    private LinearLayout column(){return ui.column();}
    private LinearLayout row(){return ui.row();}
    private TextView text(String title,int size,boolean bold){return ui.text(title,size,bold);}
    private String serverKey(){return host+":"+port;}
    void toast(String value){Toast.makeText(this,value,Toast.LENGTH_SHORT).show();}
    private void hideKeyboard(){((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(root.getWindowToken(),0);root.clearFocus();}
    // Legacy inset handling also includes the IME on non-session pages. The
    // decor-fitting call below is restricted to Android 11–14.
    @SuppressWarnings("deprecation")
    private void installRoot(String nextPage,boolean dark){
        PageHost.Motion motion=PageHost.Motion.NONE;
        if(canvas!=null&&foreground&&!page.equals(nextPage)){
            if(nextPage.equals("session"))motion=PageHost.Motion.SESSION_IN;
            else if(page.equals("session"))motion=PageHost.Motion.SESSION_OUT;
            else motion=navigatingBack||nextPage.equals("home")?PageHost.Motion.POP:PageHost.Motion.PUSH;
        }
        if(root!=null)hideKeyboard();page=nextPage;
        // Remote controls own the IME inset. Android 11–14 otherwise also resize
        // the content, unlike Android 15's enforced edge-to-edge layout.
        if(android.os.Build.VERSION.SDK_INT>=30&&android.os.Build.VERSION.SDK_INT<35)getWindow().setDecorFitsSystemWindows(!dark);
        signalBadge=null;identitySummary=null;announcementBadge=null;announcementView=null;announcementRefresh=null;
        settingsUpdateDot=null;aboutUpdateDot=null;settingsUpdateButton=null;aboutUpdateRow=null;aboutUpdateLabel=null;
        previewSwitch=null;clearPreviewsButton=null;previewCleanupError=null;previewCards.clear();recentGrid=null;
        canvas=new FrameLayout(this);canvas.setBackgroundColor(dark?Color.BLACK:BACKGROUND);
        safeArea=new FrameLayout(this);canvas.addView(safeArea,new FrameLayout.LayoutParams(-1,-1));
        root=ui.pageColumn(dark?0:nextPage.equals("home")?1200:720);
        safeArea.addView(root,new FrameLayout.LayoutParams(-1,-1,Gravity.TOP|Gravity.CENTER_HORIZONTAL));
        safeArea.setOnApplyWindowInsetsListener((view,insets)->{
            if(dark&&(pictureInPictureUi||isInPictureInPictureMode())){view.setPadding(0,0,0,0);return insets;}
            if(dark&&fullscreen){
                if(android.os.Build.VERSION.SDK_INT>=30){
                    android.graphics.Insets cut=sessionPreferences.getBoolean("avoidCutout",true)?insets.getInsets(WindowInsets.Type.displayCutout()):android.graphics.Insets.NONE;
                    view.setPadding(cut.left,cut.top,cut.right,cut.bottom);
                    if(controls!=null){android.graphics.Insets ime=insets.getInsets(WindowInsets.Type.ime());controls.keyboardInsets(Math.max(0,ime.bottom-cut.bottom),insets.isVisible(WindowInsets.Type.ime()),cut.bottom);}
                }else{
                    int left=0,top=0,right=0,bottom=0;
                    if(android.os.Build.VERSION.SDK_INT>=28&&sessionPreferences.getBoolean("avoidCutout",true)){
                        android.view.DisplayCutout cut=insets.getDisplayCutout();
                        if(cut!=null){left=cut.getSafeInsetLeft();top=cut.getSafeInsetTop();right=cut.getSafeInsetRight();bottom=cut.getSafeInsetBottom();}
                    }
                    view.setPadding(left,top,right,bottom);
                }
            }else if(dark&&android.os.Build.VERSION.SDK_INT>=30){
                android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                view.setPadding(bars.left,bars.top,bars.right,bars.bottom);
                if(controls!=null)controls.keyboardInsets(Math.max(0,insets.getInsets(WindowInsets.Type.ime()).bottom-bars.bottom),insets.isVisible(WindowInsets.Type.ime()),bars.bottom);
            }else{
                boolean tabbed="home".equals(nextPage);
                if(android.os.Build.VERSION.SDK_INT>=30){
                    // The deprecated accessor reports more than the navigation bar on 14.
                    android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                    bottomInset=bars.bottom;
                    int contentBottom="terminal".equals(nextPage)?Math.max(bars.bottom,insets.getInsets(WindowInsets.Type.ime()).bottom):bars.bottom;
                    view.setPadding(bars.left,bars.top,bars.right,tabbed?0:contentBottom);
                }else{
                    bottomInset=insets.getSystemWindowInsetBottom();
                    view.setPadding(insets.getSystemWindowInsetLeft(),insets.getSystemWindowInsetTop(),insets.getSystemWindowInsetRight(),tabbed?0:bottomInset);
                }
                if(tabbed&&tabBar!=null)tabBar.setBottomInset(bottomInset);
                return insets;
            }
            return insets;
        });
        root.setFocusableInTouchMode(true);pageHost.show(canvas,motion);
        applySystemBars(dark);
    }
    // Android 8–10 require system UI flags instead of WindowInsetsController.
    @SuppressWarnings("deprecation")
    private void applySystemBars(boolean dark){SessionWindow.apply(this,dark,fullscreen);}
    private EditText field(String hint,int type){
        EditText v=new EditText(this);v.setHint(hint);v.setContentDescription(hint);v.setInputType(type);v.setSingleLine(true);v.setTextSize(17);v.setTextColor(INK);v.setHintTextColor(SECONDARY);
        v.setPadding(dp(14),0,dp(14),0);v.setBackground(ui.background(BACKGROUND,10));v.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);return v;
    }
    private LinearLayout navigation(String title,Runnable back){
        LinearLayout bar=row();bar.setPadding(dp(12),0,dp(12),0);root.addView(bar,ui.size(-1,56));
        bar.addView(ui.iconButton("back",L10n.tr("返回"),this::navigateBack),ui.size(44,44));
        TextView label=text(title,17,true);label.setGravity(Gravity.CENTER);label.setSingleLine();label.setEllipsize(TextUtils.TruncateAt.END);bar.addView(label,new LinearLayout.LayoutParams(0,-1,1));
        bar.addView(new View(this),ui.size(44,44));backAction=back;return bar;
    }
    LinearLayout formPage(String name,String title,Runnable back){
        installRoot(name,false);navigation(title,back);ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout content=column();content.setPadding(dp(20),dp(16),dp(20),dp(28));scroll.addView(content);return content;
    }
    LinearLayout section(LinearLayout content,String title){
        return section(content,title,12);
    }
    private LinearLayout section(LinearLayout content,String title,int radius){
        return section(content,title,radius,null);
    }
    private LinearLayout section(LinearLayout content,String title,int radius,String help){
        if(!title.isEmpty()){
            TextView label=text(title,13,false);label.setTextColor(SECONDARY);label.setPadding(dp(16),dp(12),0,dp(8));
            if(help!=null)label.setTooltipText(help);
            content.addView(label);
        }
        LinearLayout card=column();ui.card(card,radius);content.addView(card);return card;
    }
    void footer(LinearLayout content,String title){TextView v=text(title,12,false);v.setTextColor(SECONDARY);v.setLineSpacing(dp(3),1);v.setPadding(dp(16),dp(8),dp(16),dp(16));content.addView(v);}
    LinearLayout link(LinearLayout parent,String title,String detail,Runnable action){
        LinearLayout item=row();item.setPadding(dp(16),dp(14),dp(12),dp(14));item.setMinimumHeight(dp(48));
        item.addView(text(title,16,false),new LinearLayout.LayoutParams(0,-2,1));TextView value=text(detail,15,false);value.setTextColor(SECONDARY);item.addView(value);
        TextView chevron=text(" ›",23,false);chevron.setTextColor(TERTIARY);item.addView(chevron);item.setContentDescription(title+(detail.isEmpty()?"":"，"+detail));item.setClickable(true);item.setFocusable(true);item.setOnClickListener(v->action.run());parent.addView(item);
        return item;
    }
    private boolean isTablet(){
        boolean tablet=getResources().getConfiguration().smallestScreenWidthDp>=600;
        if(android.os.Build.VERSION.SDK_INT>=30){
            android.graphics.Rect bounds=getWindowManager().getMaximumWindowMetrics().getBounds();
            tablet|=Math.min(bounds.width(),bounds.height())>=dp(600);
        }
        return tablet;
    }
    @android.annotation.SuppressLint("SourceLockedOrientationActivity") // Phones keep the portrait home; tablets and multi-window follow user rotation settings.
    private void updateHomeOrientation(){
        remoteOrientation.end();manualSessionOrientation=false;
        int orientation=isTablet()||isInMultiWindowMode()?ActivityInfo.SCREEN_ORIENTATION_FULL_USER:ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
        if(getRequestedOrientation()!=orientation)setRequestedOrientation(orientation);
    }
    private void rotateSessionScreen(){
        boolean landscape=getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE;
        int choice=landscape?2:1;sessionPreferences.edit().putInt("sessionRotation",choice).apply();
        applySessionRotation(choice);
    }
    private void applySessionRotation(int choice){
        if(choice!=1&&choice!=2)return;
        manualSessionOrientation=true;
        setRequestedOrientation(choice==1?ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE:ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
    }
    // ---------------------------------------------------------------- tabs --
    // Three destinations share one bottom bar. Each tab owns its scroll
    // container, so switching never rebuilds the others.

    private void home(String message){
        backAction=null;updateHomeOrientation();installRoot("home",false);
        tabBody=new FrameLayout(this);root.addView(tabBody,new LinearLayout.LayoutParams(-1,0,1));
        tabBar=new TabBar(ui,new String[]{L10n.tr("我的设备"),L10n.tr("远程协助"),L10n.tr("我的")},
                new String[]{"devices","assist","person"},tabIndex,this::selectTab);
        root.addView(tabBar,ui.size(-1,MobileUi.TAB));
        selectTab(tabIndex);
        if(!message.isEmpty())pendingConnectionMessage=message;
        showConnectionMessage();
    }

    private void selectTab(int index){
        tabIndex=Math.max(0,Math.min(2,index));
        if(tabBar!=null)tabBar.setSelected(tabIndex);
        signalBadge=null;devicesList=null;highlightRecent=null;recentGrid=null;recentCount=null;recentFilterButton=null;remote=null;
        if(tabBody==null)return;
        tabBody.removeAllViews();
        LinearLayout page=column();tabBody.addView(page,new FrameLayout.LayoutParams(-1,-1));
        switch(tabIndex){
            case 0: devicesTab(page); break;
            case 1: assistTab(page); break;
            default: profileTab(page); break;
        }
        page.setAlpha(0f);page.animate().alpha(1f).setDuration(150).start();
    }

    private LinearLayout tabContent(LinearLayout page){
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setClipToPadding(false);
        page.addView(scroll,new LinearLayout.LayoutParams(-1,-1));
        LinearLayout content=column();content.setPadding(dp(16),dp(14),dp(16),dp(28));scroll.addView(content);
        return content;
    }

    private LinearLayout iconPill(String glyph,String label,Runnable click){
        LinearLayout box=row();box.setBackground(ui.background(SUNKEN,12));box.setPadding(dp(13),0,dp(15),0);
        box.addView(ui.glyph(glyph,SECONDARY),ui.size(16,16));
        TextView text=ui.text(label,14,false);text.setTextColor(INK);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-2,-2);p.leftMargin=dp(7);box.addView(text,p);
        box.setClickable(true);box.setFocusable(true);box.setContentDescription(label);box.setOnClickListener(v->click.run());
        return box;
    }

    // ---- tab 1: devices ---------------------------------------------------

    private void devicesTab(LinearLayout page){
        LinearLayout content=tabContent(page);content.setPadding(dp(14),dp(8),dp(14),dp(20));
        LinearLayout header=row();
        TextView title=ui.text(L10n.tr("可控设备"),23,true);title.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        header.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        header.addView(iconPill("devices",L10n.tr("全部设备"),this::refreshAccountDevices),ui.size(-2,34));
        content.addView(header);
        ui.gap(content,6);

        devicesList=column();content.addView(devicesList,new LinearLayout.LayoutParams(-1,-2));
        renderAccountDevices();
        if(account!=null&&account.signedIn()&&account.devices().isEmpty())
            account.refreshDevices((ok,error,devices)->renderAccountDevices());
    }

    private void renderAccountDevices(){
        if(devicesList==null)return;
        devicesList.removeAllViews();
        if(account==null||!account.signedIn()){
            LinearLayout card=column();ui.card(card,MobileUi.RADIUS_CARD);card.setPadding(dp(18),dp(20),dp(18),dp(18));
            card.addView(ui.rowTitle(L10n.tr("登录后查看账号下的设备")));
            ui.gap(card,6);
            TextView lede=ui.detail(L10n.tr("在被控端登录同一个账号，这里会自动列出全部设备，点一下即可连接。"));lede.setLineSpacing(dp(4),1f);card.addView(lede);
            ui.gap(card,18);
            card.addView(ui.primary(L10n.tr("登录 CrossDesk"),this::openAccount),ui.size(-1,48));
            ui.gap(card,10);
            TextView manual=ui.action(L10n.tr("用设备 ID 直接连接"),BLUE,()->selectTab(1));manual.setTextSize(15);
            card.addView(manual,ui.size(-1,44));
            devicesList.addView(card);
            return;
        }
        List<AccountApi.Device> online=new ArrayList<>(),offline=new ArrayList<>();
        String self=localIdentity;
        for(AccountApi.Device device:account.devices()){
            if(!self.isEmpty()&&device.id.equals(self))continue;
            (device.online?online:offline).add(device);
        }
        if(online.isEmpty()&&offline.isEmpty()){
            LinearLayout card=column();ui.card(card,MobileUi.RADIUS_CARD);card.setPadding(dp(18),dp(22),dp(18),dp(22));
            card.addView(ui.glyph("devices",TERTIARY),ui.size(28,28));ui.gap(card,12);
            card.addView(ui.rowTitle(L10n.tr("账号下还没有设备")));ui.gap(card,6);
            TextView hint=ui.detail(L10n.tr("在被控端登录同一个账号，设备会出现在这里。"));hint.setLineSpacing(dp(4),1f);card.addView(hint);
            ui.gap(card,18);
            card.addView(ui.primary(L10n.tr("添加设备"),this::showAddDevice),ui.size(-1,48));
            ui.gap(card,10);
            card.addView(ui.secondary(L10n.tr("刷新设备列表"),this::refreshAccountDevices),ui.size(-1,48));
            ui.gap(card,8);
            card.addView(ui.action(L10n.tr("输入设备 ID 连接或打开终端"),BLUE,()->selectTab(1)),ui.size(-1,48));
            devicesList.addView(card);
            return;
        }
        deviceSection(devicesList,L10n.tr("在线设备"),online,onlineExpanded,()->{onlineExpanded=!onlineExpanded;renderAccountDevices();});
        deviceSection(devicesList,L10n.tr("离线设备"),offline,offlineExpanded,()->{offlineExpanded=!offlineExpanded;renderAccountDevices();});
        ui.gap(devicesList,10);
        addDeviceEntry(devicesList);
    }

    private void deviceSection(LinearLayout parent,String label,List<AccountApi.Device> items,boolean expanded,Runnable toggle){
        if(items.isEmpty())return;
        LinearLayout head=row();head.setPadding(0,dp(14),0,dp(10));
        head.addView(ui.sectionLabel(label+"  "+items.size()),new LinearLayout.LayoutParams(0,-2,1));
        ImageView chevron=ui.glyph("chevron",TERTIARY);
        head.addView(chevron,ui.size(13,13));chevron.setRotation(expanded?90:0);
        head.setClickable(true);head.setFocusable(true);head.setContentDescription(label);
        head.setOnClickListener(v->toggle.run());
        parent.addView(head);
        if(!expanded)return;
        for(AccountApi.Device device:items){parent.addView(accountDeviceRow(device));ui.gap(parent,10);}
    }

    private View accountDeviceRow(AccountApi.Device device){
        LinearLayout card=row();ui.card(card,MobileUi.RADIUS_CARD);card.setMinimumHeight(dp(62));card.setPadding(0,0,dp(12),0);
        card.setClipToOutline(true);
        FrameLayout thumb=new FrameLayout(this);thumb.setBackgroundColor(0xFF16233A);
        thumb.addView(ui.glyph("devices",0x66FFFFFF),new FrameLayout.LayoutParams(dp(24),dp(24),Gravity.CENTER));
        ImageView image=new ImageView(this);image.setScaleType(ImageView.ScaleType.CENTER_CROP);image.setVisibility(View.VISIBLE);image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        thumb.addView(image,new FrameLayout.LayoutParams(-1,-1));
        if(device.online){
            LinearLayout badge=row();badge.setBackground(ui.background(0xB3000000,10));badge.setPadding(dp(6),dp(2),dp(8),dp(2));
            View dot=new View(this);dot.setBackground(ui.background(0xFF34D058,99));badge.addView(dot,ui.size(5,5));
            TextView online=ui.text(L10n.tr("在线"),9,true);online.setTextColor(INVERSE);LinearLayout.LayoutParams op=new LinearLayout.LayoutParams(-2,-2);op.leftMargin=dp(4);badge.addView(online,op);
            FrameLayout.LayoutParams bp=new FrameLayout.LayoutParams(-2,-2);bp.gravity=Gravity.TOP|Gravity.START;bp.leftMargin=dp(7);bp.topMargin=dp(7);
            thumb.addView(badge,bp);
        }
        card.addView(thumb,new LinearLayout.LayoutParams(dp(100),-1));
        String deviceId=device.id;Runnable load=()->{
            if(!image.isAttachedToWindow())return;Object binding=new Object();image.setTag(binding);
            previews.load(serverKey(),deviceId,bitmap->{
                if(image.getTag()!=binding||!image.isAttachedToWindow()){if(bitmap!=null)bitmap.recycle();return;}
                if(bitmap!=null){image.setImageBitmap(bitmap);image.setVisibility(View.VISIBLE);}
            });
        };
        image.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            public void onViewAttachedToWindow(View view){load.run();}
            public void onViewDetachedFromWindow(View view){image.setTag(null);}
        });
        LinearLayout body=column();LinearLayout.LayoutParams bodyParams=new LinearLayout.LayoutParams(0,-2,1);bodyParams.leftMargin=dp(12);card.addView(body,bodyParams);
        String shown=device.note.isEmpty()?(device.name.isEmpty()?formatId(device.id):device.name):device.note;
        View.OnClickListener openPage=v->showDevicePage(device);
        body.setClickable(true);body.setFocusable(true);body.setContentDescription(shown+" · "+L10n.tr("设备详情"));body.setOnClickListener(openPage);
        TextView name=ui.text(shown,16,true);
        name.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        name.setSingleLine();name.setEllipsize(TextUtils.TruncateAt.END);body.addView(name);
        ui.gap(body,4);
        LinearLayout meta=row();meta.addView(ui.glyph(device.name.toLowerCase(java.util.Locale.ROOT).contains("android")?"person":"windows",TERTIARY),ui.size(12,12));
        TextView detail=ui.text("ID "+formatId(device.id),11,false);detail.setTextColor(SECONDARY);
        LinearLayout.LayoutParams mp=new LinearLayout.LayoutParams(-2,-2);mp.leftMargin=dp(4);meta.addView(detail,mp);
        body.addView(meta);
        card.addView(ui.glyph("chevron",0xFFC7CBD1),ui.size(14,14));
        card.setClickable(true);card.setFocusable(true);
        card.setContentDescription(shown+"，ID "+device.id+"，"+(device.online?L10n.tr("在线"):L10n.tr("离线")));
        card.setOnClickListener(openPage);
        thumb.setClickable(true);thumb.setFocusable(true);
        thumb.setContentDescription(L10n.tr("进入远程桌面")+" · "+shown);
        thumb.setOnClickListener(v->{pendingDeviceAction="";pendingDeviceViewOnly=false;promptConnection(device.id);});
        body.setClickable(true);body.setFocusable(true);
        body.setContentDescription(shown+" · "+L10n.tr("设备详情"));
        body.setOnClickListener(v->showDevicePage(device));
        card.setOnLongClickListener(v->{showDeviceActions(device);return true;});
        return card;
    }

    private void showDevicePage(AccountApi.Device device){
        activeDeviceToolsId=device.id;deviceToolEditing=false;deviceToolOrderDraft="";detailDevice=device;
        backAction=()->home("");installRoot("device",false);buildDeviceHeader(device);
        deviceHomePage=column();deviceHomePage.setPadding(dp(14),dp(8),dp(14),dp(12));
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(false);scroll.setClipToPadding(false);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));scroll.addView(deviceHomePage);

        int width=Math.max(dp(260),root.getWidth()>0?root.getWidth()-dp(28):getResources().getDisplayMetrics().widthPixels-dp(28));
        int heroHeight=Math.round(width*(573f/996f));
        LinearLayout quickCard=column();ui.card(quickCard,MobileUi.RADIUS_CARD);quickCard.setClipToOutline(true);
        FrameLayout hero=new FrameLayout(this);hero.setBackgroundColor(0xFF061329);
        ImageView shot=new ImageView(this);shot.setScaleType(ImageView.ScaleType.CENTER_CROP);shot.setBackgroundColor(0xFF061329);shot.setImageResource(R.drawable.uu_detail_hero_preview);hero.addView(shot,new FrameLayout.LayoutParams(-1,-1));detailPreview=shot;
        previews.load(serverKey(),device.id,bitmap->{if(!isFinishing()&&shot==detailPreview&&bitmap!=null){shot.setImageBitmap(bitmap);}});
        LinearLayout enterWrap=column();enterWrap.setGravity(Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);enterWrap.setPadding(0,0,0,dp(24));enterWrap.setBackgroundColor(0x10000000);
        TextView enter=ui.text(L10n.tr("进入桌面")+"  ›",15,true);enter.setTextColor(Color.WHITE);enter.setShadowLayer(dp(2),0,dp(1),Color.BLACK);enter.setGravity(Gravity.CENTER);enterWrap.addView(enter,ui.size(-2,-2));
        enterWrap.setClickable(true);enterWrap.setFocusable(true);enterWrap.setContentDescription(L10n.tr("进入远程桌面"));enterWrap.setOnClickListener(v->promptConnection(device.id));
        hero.addView(enterWrap,new FrameLayout.LayoutParams(-1,-1));
        quickCard.addView(hero,new LinearLayout.LayoutParams(-1,heroHeight));

        LinearLayout quick=row();quick.setGravity(Gravity.CENTER_VERTICAL);quick.setBackgroundColor(0xFFF7F9FC);
        String[] shortcuts=orderedTools();
        for(int i=0;i<Math.min(DEVICE_TOOL_SHORTCUTS,shortcuts.length);i++){
            String action=shortcuts[i];quick.addView(deviceQuickAction(device,toolIcon(action),toolLabel(action),action),new LinearLayout.LayoutParams(0,dp(57),1));addQuickDivider(quick);
        }
        quick.addView(deviceQuickAction(device,"apps",L10n.tr("更多"),"more"),new LinearLayout.LayoutParams(0,dp(57),1));
        quickCard.addView(quick,new LinearLayout.LayoutParams(-1,dp(57)));
        deviceHomePage.addView(quickCard,new LinearLayout.LayoutParams(-1,-2));

        TextView heading=ui.text(L10n.tr("快速启动"),16,true);heading.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        LinearLayout.LayoutParams headingLp=new LinearLayout.LayoutParams(-1,-2);headingLp.setMargins(dp(4),dp(22),0,dp(12));deviceHomePage.addView(heading,headingLp);
        LinearLayout quickAppsPanel=column();quickAppsPanel.setPadding(dp(8),dp(4),dp(8),dp(10));
        renderQuickApps(quickAppsPanel,device);
        DashedPanel apps=new DashedPanel(this);apps.setForegroundGravity(Gravity.CENTER);apps.setClickable(true);apps.setFocusable(true);apps.setContentDescription(L10n.tr("添加应用"));apps.setOnClickListener(v->showAddQuickApp(device));
        LinearLayout empty=column();empty.setGravity(Gravity.CENTER);
        TextView plus=ui.text("+",29,false);plus.setGravity(Gravity.CENTER);plus.setTextColor(0xFF6B7074);plus.setBackground(ui.background(0xFFE6E9EB,99));empty.addView(plus,ui.size(56,56));
        TextView add=ui.text(L10n.tr("添加应用"),15,false);add.setGravity(Gravity.CENTER);add.setTextColor(0xFF555B60);LinearLayout.LayoutParams addLp=new LinearLayout.LayoutParams(-1,-2);addLp.topMargin=dp(10);empty.addView(add,addLp);
        apps.addView(empty,new FrameLayout.LayoutParams(-1,-1));
        int panelHeight=Math.max(dp(380),getResources().getDisplayMetrics().heightPixels-heroHeight-dp(64+8+57+22+12+48+48));
        quickAppsPanel.addView(apps,new LinearLayout.LayoutParams(-1,panelHeight));deviceHomePage.addView(quickAppsPanel,new LinearLayout.LayoutParams(-1,-2));
    }

    private void buildDeviceHeader(AccountApi.Device device){
        FrameLayout header=new FrameLayout(this);header.setClipChildren(false);
        LinearLayout.LayoutParams headerLp=new LinearLayout.LayoutParams(-1,dp(64));headerLp.leftMargin=dp(6);headerLp.rightMargin=dp(6);root.addView(header,headerLp);
        View back=ui.iconButton("back",L10n.tr("返回"),this::navigateBack);FrameLayout.LayoutParams backLp=new FrameLayout.LayoutParams(dp(40),dp(44),Gravity.START|Gravity.CENTER_VERTICAL);backLp.leftMargin=dp(2);header.addView(back,backLp);
        // Reference: status pill hugs the name, both left-aligned after the back arrow.
        LinearLayout title=row();title.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
        FrameLayout.LayoutParams titleLp=new FrameLayout.LayoutParams(-1,-1);titleLp.leftMargin=dp(48);titleLp.rightMargin=dp(40);title.setPadding(dp(6),0,0,0);
        int pillText=13;
        LinearLayout badge=row();badge.setGravity(Gravity.CENTER);badge.setBackground(ui.background(0xFF17191D,99));badge.setPadding(dp(7),0,dp(9),0);
        View dot=new View(this);dot.setBackground(ui.background(device.online?GREEN:TERTIARY,99));badge.addView(dot,ui.size(7,7));TextView state=ui.text(device.online?L10n.tr("在线"):L10n.tr("离线"),pillText,true);state.setTextColor(INVERSE);state.setIncludeFontPadding(false);LinearLayout.LayoutParams stateLp=new LinearLayout.LayoutParams(-2,-2);stateLp.leftMargin=dp(4);badge.addView(state,stateLp);
        title.addView(badge,ui.size(-2,26));
        TextView name=ui.text(device.displayName(),pillText+7,true);name.setSingleLine();name.setEllipsize(TextUtils.TruncateAt.END);name.setIncludeFontPadding(false);LinearLayout.LayoutParams nameLp=new LinearLayout.LayoutParams(-2,-2);nameLp.leftMargin=dp(8);title.addView(name,nameLp);        header.addView(title,titleLp);
        View more=ui.iconButton("more_vertical",L10n.tr("设备操作"),()->showDeviceActions(device));FrameLayout.LayoutParams moreLp=new FrameLayout.LayoutParams(dp(36),dp(44),Gravity.END|Gravity.CENTER_VERTICAL);header.addView(more,moreLp);
    }

    private View deviceQuickAction(AccountApi.Device device,String icon,String label,String action){
        LinearLayout item=column();item.setGravity(Gravity.CENTER);item.setClickable(true);item.setFocusable(true);item.setContentDescription(label);
        ImageView glyph=ui.glyph(icon,INK);item.addView(glyph,ui.size(22,22));TextView caption=ui.text(label,13,false);caption.setGravity(Gravity.CENTER);LinearLayout.LayoutParams captionLp=new LinearLayout.LayoutParams(-1,-2);captionLp.topMargin=dp(4);item.addView(caption,captionLp);
        item.setOnClickListener(v->{if(action.equals("more")){deviceToolEditing=false;deviceToolOrderDraft="";showDeviceToolsPage(device);return;}runDeviceTool(device,action);});return item;
    }
    private void addQuickDivider(LinearLayout parent){View line=new View(this);line.setBackgroundColor(0xFFE0E3E5);LinearLayout.LayoutParams p=ui.size(1,40);parent.addView(line,p);}

    private String[] orderedTools(){
        java.util.ArrayList<String> result=new java.util.ArrayList<>();String stored=getSharedPreferences("device_ui_v1",MODE_PRIVATE).getString("tool_order","");
        if(deviceToolEditing&&!deviceToolOrderDraft.isEmpty())stored=deviceToolOrderDraft;
        for(String id:stored.split(","))if(java.util.Arrays.asList(DEVICE_TOOL_IDS).contains(id)&&!result.contains(id))result.add(id);
        for(String id:DEFAULT_DEVICE_TOOL_ORDER)if(!result.contains(id))result.add(id);return result.toArray(new String[0]);
    }

    private void showDeviceToolsPage(AccountApi.Device device){
        if(!device.id.equals(activeDeviceToolsId)){deviceToolEditing=false;deviceToolOrderDraft="";}activeDeviceToolsId=device.id;backAction=()->showDevicePage(device);
        installRoot("device-tools",false);
        FrameLayout header=new FrameLayout(this);root.addView(header,ui.size(-1,66));
        View leftAction;
        if(deviceToolEditing){leftAction=headerAction(L10n.tr("取消"),()->{deviceToolOrderDraft="";deviceToolEditing=false;showDeviceToolsPage(device);});}else{leftAction=ui.iconButton("back",L10n.tr("返回"),this::navigateBack);}
        FrameLayout.LayoutParams leftLp=new FrameLayout.LayoutParams(dp(76),dp(52),Gravity.START|Gravity.CENTER_VERTICAL);leftLp.leftMargin=dp(8);header.addView(leftAction,leftLp);
        TextView title=ui.text(L10n.tr("更多工具"),22,true);title.setGravity(Gravity.CENTER);title.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));header.addView(title,new FrameLayout.LayoutParams(-1,-1));
        if(deviceToolEditing){View save=headerAction(L10n.tr("保存"),()->{saveDeviceToolOrder();deviceToolOrderDraft="";deviceToolEditing=false;showDeviceToolsPage(device);});FrameLayout.LayoutParams saveLp=new FrameLayout.LayoutParams(dp(76),dp(52),Gravity.END|Gravity.CENTER_VERTICAL);saveLp.rightMargin=dp(8);header.addView(save,saveLp);}
        else{View order=headerAction(L10n.tr("调整顺序"),()->{deviceToolEditing=true;deviceToolOrderDraft=android.text.TextUtils.join(",",java.util.Arrays.asList(orderedTools()));showDeviceToolsPage(device);});FrameLayout.LayoutParams orderLp=new FrameLayout.LayoutParams(dp(110),dp(52),Gravity.END|Gravity.CENTER_VERTICAL);orderLp.rightMargin=dp(8);header.addView(order,orderLp);}
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(false);scroll.setClipToPadding(false);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        deviceToolsList=column();deviceToolsList.setPadding(dp(14),dp(8),dp(14),dp(18));scroll.addView(deviceToolsList);renderDeviceTools(device);
    }
    private View headerAction(String title,Runnable action){TextView button=ui.text(title,15,true);button.setTextColor(BLUE);button.setGravity(Gravity.CENTER);button.setClickable(true);button.setFocusable(true);button.setOnClickListener(v->action.run());return button;}

    private void renderDeviceTools(AccountApi.Device device){
        if(deviceToolsList==null)return;deviceToolsList.removeAllViews();renderedDeviceToolRows.clear();String[] order=orderedTools();
        LinearLayout card=column();ui.card(card,MobileUi.RADIUS_CARD);card.setClipToOutline(true);deviceToolsList.addView(card,new LinearLayout.LayoutParams(-1,-2));
        for(int i=0;i<order.length;i++){
            final int index=i;final String id=order[i];LinearLayout row=row();row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(dp(15),0,dp(12),0);row.setBackgroundColor(index<DEVICE_TOOL_SHORTCUTS?0xFFE3E7E9:CARD);
            ImageView icon=ui.glyph(toolIcon(id),toolAvailable(id,device)?INK:TERTIARY);row.addView(icon,ui.size(24,24));TextView label=ui.text(toolLabel(id),17,false);label.setTextColor(toolAvailable(id,device)?INK:TERTIARY);LinearLayout.LayoutParams labelLp=new LinearLayout.LayoutParams(0,-2,1);labelLp.setMarginStart(dp(14));row.addView(label,labelLp);renderedDeviceToolRows.add(row);
            if(deviceToolEditing){ImageView handle=ui.glyph("drag",0xFF9CA1A4);handle.setContentDescription(L10n.tr("拖动调整顺序"));row.addView(handle,ui.size(38,44));handle.setOnTouchListener((v,event)->{
                switch(event.getActionMasked()){
                    case MotionEvent.ACTION_DOWN:{dragToolStartIndex=index;dragToolInitialSource=index;dragToolTarget=index;dragToolStartRawY=event.getRawY();dragToolOffset=0;dragToolStartOrder=android.text.TextUtils.join(",",java.util.Arrays.asList(orderedTools()));dragToolPitch=renderedDeviceToolRows.size()>1?Math.max(dp(45),renderedDeviceToolRows.get(1).getTop()-renderedDeviceToolRows.get(0).getTop()):dp(46);row.setAlpha(.9f);row.setElevation(dp(5));return true;}
                    case MotionEvent.ACTION_MOVE:{if(dragToolStartIndex<0)return true;dragToolOffset=event.getRawY()-dragToolStartRawY;row.setTranslationY(dragToolOffset);int target=Math.max(0,Math.min(order.length-1,dragToolInitialSource+Math.round(dragToolOffset/dragToolPitch)));if(target!=dragToolTarget){dragToolTarget=target;animateToolRows(target,dragToolInitialSource);deviceToolOrderDraft=moveDeviceToolOrder(dragToolStartOrder,dragToolInitialSource,target);}return true;}
                    case MotionEvent.ACTION_UP:case MotionEvent.ACTION_CANCEL:{boolean commit=event.getActionMasked()==MotionEvent.ACTION_UP;int target=dragToolTarget;row.animate().translationY(0).alpha(1).setDuration(130).withEndAction(()->{row.setElevation(0);dragToolStartIndex=dragToolInitialSource=dragToolTarget=-1;dragToolOffset=0;if(!commit){deviceToolOrderDraft=dragToolStartOrder;}else{deviceToolOrderDraft=moveDeviceToolOrder(dragToolStartOrder,index,target);}animateToolRows(index,index);renderDeviceTools(device);}).start();return true;}                }return true;
            });}else{ImageView chevron=ui.glyph("chevron",0xFF9DA2A5);row.addView(chevron,ui.size(16,16));row.setClickable(true);row.setFocusable(true);row.setOnClickListener(v->runDeviceTool(device,id));}
            card.addView(row,new LinearLayout.LayoutParams(-1,dp(45)));
            if(i+1<order.length){View line=new View(this);line.setBackgroundColor(0xFFD5D9DB);LinearLayout.LayoutParams lineLp=new LinearLayout.LayoutParams(-1,Math.max(1,dp(.55f)));lineLp.leftMargin=dp(47);card.addView(line,lineLp);}
        }
    }
    private void animateToolRows(int target,int source){float pitch=dragToolStartIndex>=0?dragToolPitch:dp(45);for(int n=0;n<renderedDeviceToolRows.size();n++){View sibling=renderedDeviceToolRows.get(n);float shift=0;if(target>source&&n>source&&n<=target)shift=-pitch;else if(target<source&&n>=target&&n<source)shift=pitch;if(n!=source)sibling.animate().translationY(shift).setDuration(110).start();}}
    private void reorderDeviceTools(int from,int to){String[] ids=orderedTools();if(from<0||to<0||from>=ids.length||to>=ids.length||from==to)return;String moving=ids[from];ArrayList<String> list=new ArrayList<>(java.util.Arrays.asList(ids));list.remove(from);list.add(to,moving);deviceToolOrderDraft=android.text.TextUtils.join(",",list);}
    private void saveDeviceToolOrder(){if(!deviceToolOrderDraft.isEmpty())getSharedPreferences("device_ui_v1",MODE_PRIVATE).edit().putString("tool_order",deviceToolOrderDraft).apply();}
    private String toolLabel(String id){for(int i=0;i<DEVICE_TOOL_IDS.length;i++)if(DEVICE_TOOL_IDS[i].equals(id))return L10n.tr(DEVICE_TOOL_NAMES[i]);return id;}
    private String toolIcon(String id){for(int i=0;i<DEVICE_TOOL_IDS.length;i++)if(DEVICE_TOOL_IDS[i].equals(id))return DEVICE_TOOL_ICONS[i];return "display";}
    private boolean toolAvailable(String id,AccountApi.Device device){return !id.equals("wake")||!device.online;}
    private String moveDeviceToolOrder(String stored,int from,int to){
        if(stored==null||stored.isEmpty())return stored;
        ArrayList<String> ids=new ArrayList<>(java.util.Arrays.asList(stored.split(",")));
        if(from<0||to<0||from>=ids.size()||to>=ids.size()||from==to)return stored;
        String moving=ids.remove(from);ids.add(to,moving);return android.text.TextUtils.join(",",ids);
    }

    private void runDeviceTool(AccountApi.Device device,String action){
        if(action.equals("terminal")){showTerminalSessions(device);return;}
        if(action.equals("wake")){toast(L10n.tr("远程开机需要配置网络唤醒"));return;}
        if(action.equals("file")){showTransferPage(device);return;}
        if(action.equals("watch")){pendingDeviceAction="watch";pendingDeviceViewOnly=true;}
        else if(action.equals("restart")||action.equals("shutdown"))pendingDeviceAction=action;
        else return;
        promptConnection(device.id);
    }

    private void showTransferPage(AccountApi.Device device){
        detailDevice=device;backAction=()->showDevicePage(device);transferRecords.clear();installRoot("transfer",false);
        FrameLayout header=new FrameLayout(this);root.addView(header,ui.size(-1,66));
        View close=ui.iconButton("close",L10n.tr("关闭"),this::navigateBack);FrameLayout.LayoutParams closeLp=new FrameLayout.LayoutParams(dp(48),dp(48),Gravity.START|Gravity.CENTER_VERTICAL);header.addView(close,closeLp);
        TextView title=ui.text(device.displayName(),21,true);title.setGravity(Gravity.CENTER);header.addView(title,new FrameLayout.LayoutParams(-1,-1));
        ScrollView scroll=new ScrollView(this);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));transferContent=column();scroll.addView(transferContent);renderTransferPage(device);
    }
    private void renderTransferPage(AccountApi.Device device){
        if(transferContent==null)return;transferContent.removeAllViews();
        LinearLayout actions=row();actions.setGravity(Gravity.CENTER);actions.setPadding(dp(8),dp(16),dp(8),dp(18));
        transferAction(actions,"image",L10n.tr("发送照片 & 视频"),()->pickTransfer(device,"media"));
        transferAction(actions,"folder",L10n.tr("发送文件"),()->pickTransfer(device,"file"));
        transferAction(actions,"transfer",L10n.tr("从电脑下载文件到手机"),()->{if(ready&&session!=null)toast(L10n.tr("请在远端文件传输面板选择文件发送到此设备"));else{pendingDeviceAction="transfer-receive";promptConnection(device.id);}});
        transferContent.addView(actions,new LinearLayout.LayoutParams(-1,dp(142)));View separator=new View(this);separator.setBackgroundColor(0xFFE2E5E8);transferContent.addView(separator,new LinearLayout.LayoutParams(-1,dp(1)));
        String[] groups={L10n.tr("传输中"),L10n.tr("已接收"),L10n.tr("已发送")};
        for(int group=0;group<groups.length;group++){
            int index=group;ArrayList<TransferRecord> records=new ArrayList<>();for(TransferRecord record:transferRecords)if((index==0&&record.progress>=0&&record.progress<1)||(index==1&&!record.sending&&record.progress>=1)||(index==2&&record.sending&&record.progress>=1))records.add(record);
            LinearLayout heading=row();heading.setPadding(dp(18),dp(20),dp(18),dp(12));TextView label=ui.text(groups[group]+" ("+records.size()+")",16,false);label.setTextColor(SECONDARY);heading.addView(label,new LinearLayout.LayoutParams(0,-2,1));if(index==2&&records.size()>0){TextView clear=ui.text(L10n.tr("♧ 清空记录"),14,false);clear.setTextColor(SECONDARY);clear.setOnClickListener(v->{transferRecords.removeIf(r->r.progress>=1);renderTransferPage(device);});heading.addView(clear);}heading.setClickable(true);heading.setOnClickListener(v->{transferGroupsExpanded[index]=!transferGroupsExpanded[index];renderTransferPage(device);});transferContent.addView(heading);
            if(transferGroupsExpanded[index])for(TransferRecord record:records)transferContent.addView(transferRow(record));
        }
        LinearLayout footer=column();footer.setGravity(Gravity.CENTER);footer.setPadding(dp(16),dp(22),dp(16),dp(24));TextView note=ui.text(L10n.tr("文件传输将通过当前远程会话进行。"),13,false);note.setGravity(Gravity.CENTER);note.setTextColor(SECONDARY);footer.addView(note);transferContent.addView(footer);
    }
    private void transferAction(LinearLayout row,String icon,String label,Runnable action){LinearLayout item=column();item.setGravity(Gravity.CENTER);ImageView symbol=ui.glyph(icon.equals("image")?"image":icon.equals("folder")?"transfer":"receive",BLUE);symbol.setPadding(dp(16),dp(16),dp(16),dp(16));symbol.setBackground(ui.background(CARD,99));item.addView(symbol,ui.size(62,62));TextView text=ui.text(label,12,false);text.setGravity(Gravity.CENTER);text.setTextColor(SECONDARY);text.setMaxLines(2);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(8);item.addView(text,lp);item.setClickable(true);item.setContentDescription(label);item.setOnClickListener(v->action.run());row.addView(item,new LinearLayout.LayoutParams(0,-1,1));}
    private View transferRow(TransferRecord record){LinearLayout row=row();row.setPadding(dp(20),dp(10),dp(18),dp(10));ImageView icon=ui.glyph(record.name.toLowerCase(java.util.Locale.ROOT).matches(".*\\.(jpg|jpeg|png|gif|webp|mp4|mov)$")?"image":"transfer",0xFF8A9095);row.addView(icon,ui.size(28,28));LinearLayout detail=column();LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-2,1);p.leftMargin=dp(12);row.addView(detail,p);TextView name=ui.text(record.name,16,false);detail.addView(name);TextView meta=ui.text(record.progress<0?L10n.tr("传输失败"):record.progress>=1?L10n.tr("已完成"):String.format(java.util.Locale.getDefault(),"%.0f%%",record.progress*100),14,false);meta.setTextColor(SECONDARY);detail.addView(meta);if(!record.sending&&record.file!=null){TextView save=ui.text(L10n.tr("保存"),14,true);save.setTextColor(BLUE);row.addView(save);row.setOnClickListener(v->{receivedFile=record.file;saveReceivedFile();});}return row;}
    private void pickTransfer(AccountApi.Device device,String kind){
        if(!ready||session==null||!connectedRemote.equals(device.id)){detailDevice=device;pendingDeviceAction="transfer-"+kind;promptConnection(device.id);return;}
        openTransferPicker(kind);
    }
    private void openTransferPicker(String kind){
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE);
        if("media".equals(kind)){intent.setType("*/*");intent.putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"image/*","video/*"});openDocument(intent,PICK_MEDIA);}
        else{intent.setType("*/*");openDocument(intent,PICK_FILE);}
    }
    private JSONArray quickAppList(String deviceId){
        try{return new JSONArray(getSharedPreferences("quick_apps_v1",MODE_PRIVATE).getString(deviceId,"[]"));}catch(Exception ignored){return new JSONArray();}
    }
    private void saveQuickAppList(String deviceId,JSONArray apps){getSharedPreferences("quick_apps_v1",MODE_PRIVATE).edit().putString(deviceId,apps.toString()).apply();}
    private void showAddQuickApp(AccountApi.Device device){
        if(session!=null&&(!ready||!session.toolOnly||!connectedRemote.equals(device.id))){
            toast(L10n.tr("请先结束当前远程会话，再连接此设备"));return;
        }
        detailDevice=device;quickCatalogWaitingDevice=device.id;quickCatalogWaitingLaunch=false;quickCatalogWaitingAppId="";
        if(session==null)promptTerminal(device.id);
        waitForQuickCatalogReady(device);
    }
    private void waitForQuickCatalogReady(AccountApi.Device device){
        if(quickCatalogReadyCheck!=null)mainHandler.removeCallbacks(quickCatalogReadyCheck);
        final long deadline=android.os.SystemClock.elapsedRealtime()+30000;
        quickCatalogReadyCheck=new Runnable(){@Override public void run(){
            if(!device.id.equals(quickCatalogWaitingDevice))return;
            if(!ready||session==null||!session.toolOnly||!connectedRemote.equals(device.id)){
                if(android.os.SystemClock.elapsedRealtime()<deadline)mainHandler.postDelayed(this,250);
                else{quickCatalogWaitingDevice="";quickCatalogWaitingAppId="";toast(L10n.tr("终端会话未能就绪，请重试"));}
                return;
            }
            if(!"running".equals(session.terminal.status)){
                if(android.os.SystemClock.elapsedRealtime()<deadline)mainHandler.postDelayed(this,250);
                else{quickCatalogWaitingDevice="";quickCatalogWaitingAppId="";toast(L10n.tr("终端会话未能就绪，请重试"));}
                return;
            }
            quickCatalogWaitingDevice="";quickCatalogReadyCheck=null;
            if(quickCatalogWaitingLaunch){String appId=quickCatalogWaitingAppId;quickCatalogWaitingAppId="";quickCatalogWaitingLaunch=false;sendQuickAppLaunch(device,appId);}
            else requestQuickAppCatalog(device);
        }};
        mainHandler.post(quickCatalogReadyCheck);
    }
    private void requestQuickAppCatalog(AccountApi.Device device){
        if(!ready||session==null||!session.toolOnly||!connectedRemote.equals(device.id)){toast(L10n.tr("请先连接此设备的终端会话"));return;}
        long requestId=session.appsRequest(true,"");if(requestId==0){toast(L10n.tr("被控端不支持快速启动应用目录"));return;}
        pendingQuickAppOps.put(requestId,"list");pendingQuickCatalogDevices.put(requestId,device);
    }
    private void chooseQuickApps(AccountApi.Device device,JSONArray catalog){
        ArrayList<JSONObject> candidates=new ArrayList<>();ArrayList<String> labels=new ArrayList<>();
        for(int i=0;i<catalog.length()&&i<128;i++){JSONObject app=catalog.optJSONObject(i);if(app==null)continue;String id=app.optString("id"),name=app.optString("name");if(id.matches("qa-[0-9a-f]{32}")&&!name.trim().isEmpty()){candidates.add(app);labels.add(name);}}
        if(candidates.isEmpty()){new AlertDialog.Builder(this).setTitle(L10n.tr("添加应用")).setMessage(L10n.tr("被控端没有提供可用的快速启动应用。" )).setPositiveButton(L10n.tr("知道了"),null).show();return;}
        JSONArray saved=quickAppList(device.id);java.util.HashSet<String> selected=new java.util.HashSet<>();for(int i=0;i<saved.length();i++){JSONObject row=saved.optJSONObject(i);if(row!=null)selected.add(row.optString("id"));}
        boolean[] checked=new boolean[candidates.size()];for(int i=0;i<candidates.size();i++)checked[i]=selected.contains(candidates.get(i).optString("id"));
        new AlertDialog.Builder(this).setTitle(L10n.tr("选择快速启动应用")).setMultiChoiceItems(labels.toArray(new String[0]),checked,(dialog,which,isChecked)->checked[which]=isChecked)
            .setNegativeButton(L10n.tr("取消"),null).setPositiveButton(L10n.tr("保存"),(dialog,which)->{
                JSONArray next=new JSONArray();try{for(int i=0;i<candidates.size();i++)if(checked[i]){JSONObject app=candidates.get(i);next.put(new JSONObject().put("id",app.optString("id")).put("name",app.optString("name")));}}
                catch(org.json.JSONException error){toast(L10n.tr("快速启动应用保存失败"));return;}
                saveQuickAppList(device.id,next);showDevicePage(device);
            }).show();
    }
    private void launchQuickApp(AccountApi.Device device,String appId){
        if(!appId.matches("qa-[0-9a-f]{32}")){toast(L10n.tr("快速启动应用标识无效"));return;}
        if(session!=null&&(!ready||!session.toolOnly||!connectedRemote.equals(device.id))){toast(L10n.tr("请先结束当前远程会话，再连接此设备"));return;}
        detailDevice=device;
        if(!ready||session==null||!session.toolOnly||!connectedRemote.equals(device.id)){
            quickCatalogWaitingDevice=device.id;quickCatalogWaitingLaunch=true;quickCatalogWaitingAppId=appId;
            if(session==null)promptTerminal(device.id);waitForQuickCatalogReady(device);return;
        }
        sendQuickAppLaunch(device,appId);
    }
    private void sendQuickAppLaunch(AccountApi.Device device,String appId){
        if(!ready||session==null||!session.toolOnly||!connectedRemote.equals(device.id)){toast(L10n.tr("终端会话尚未就绪"));return;}
        long requestId=session.appsRequest(false,appId);
        if(requestId==0)toast(L10n.tr("快速启动请求未能发送"));else pendingQuickAppOps.put(requestId,"launch");
    }
    private void renderQuickApps(LinearLayout parent,AccountApi.Device device){
        JSONArray saved=quickAppList(device.id);if(saved.length()==0)return;
        int columns=3;for(int start=0;start<saved.length();start+=columns){LinearLayout line=row();line.setGravity(Gravity.TOP);parent.addView(line);for(int j=0;j<columns;j++){int idx=start+j;View cell=new View(this);if(idx<saved.length()){JSONObject app=saved.optJSONObject(idx);if(app!=null){LinearLayout tile=column();tile.setGravity(Gravity.CENTER);ImageView glyph=ui.glyph("apps",BLUE);glyph.setPadding(dp(14),dp(14),dp(14),dp(14));glyph.setBackground(ui.background(0xFFFFFFFF,10));tile.addView(glyph,ui.size(54,54));TextView name=ui.text(app.optString("name"),12,false);name.setGravity(Gravity.CENTER);name.setMaxLines(2);name.setEllipsize(TextUtils.TruncateAt.END);LinearLayout.LayoutParams np=new LinearLayout.LayoutParams(-1,dp(34));np.topMargin=dp(6);tile.addView(name,np);tile.setClickable(true);tile.setOnClickListener(v->launchQuickApp(device,app.optString("id")));tile.setOnLongClickListener(v->{new AlertDialog.Builder(this).setItems(new String[]{L10n.tr("启动"),L10n.tr("移除")},(d,w)->{if(w==0)launchQuickApp(device,app.optString("id"));else{JSONArray old=quickAppList(device.id),next=new JSONArray();for(int k=0;k<old.length();k++){JSONObject a=old.optJSONObject(k);if(a!=null&&!a.optString("id").equals(app.optString("id")))next.put(a);}saveQuickAppList(device.id,next);showDevicePage(device);}}).show();return true;});cell=tile;}}line.addView(cell,new LinearLayout.LayoutParams(0,dp(104),1));}}
    }

    private void addDeviceEntry(LinearLayout parent){
        LinearLayout entry=row();entry.setPadding(dp(2),0,dp(2),0);
        entry.addView(ui.glyph("plus",BLUE),ui.size(18,18));
        TextView label=ui.text(L10n.tr("添加设备"),15,false);label.setTextColor(BLUE);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);lp.leftMargin=dp(8);entry.addView(label,lp);
        entry.setClickable(true);entry.setFocusable(true);entry.setContentDescription(L10n.tr("添加设备"));
        entry.setOnClickListener(v->showAddDevice());
        parent.addView(entry,ui.size(-1,48));
    }

    private void showAddDevice(){
        if(account==null||!account.signedIn()){openAccount();return;}
        LinearLayout fields=column();fields.setPadding(dp(20),dp(8),dp(20),0);
        EditText idField=field(L10n.tr("设备 ID"),InputType.TYPE_CLASS_NUMBER);
        EditText noteField=field(L10n.tr("备注（可选）"),InputType.TYPE_CLASS_TEXT);
        fields.addView(idField,ui.size(-1,48));ui.gap(fields,10);fields.addView(noteField,ui.size(-1,48));
        new AlertDialog.Builder(this).setTitle(L10n.tr("添加设备"))
            .setView(fields).setNegativeButton(L10n.tr("取消"),null)
            .setPositiveButton(L10n.tr("添加"),(dialog,which)->{
                String id=idField.getText().toString().replaceAll("[^0-9]","");
                if(id.length()!=9){toast(L10n.tr("设备 ID 是 9 位数字"));return;}
                account.addDevice(id,noteField.getText().toString().trim(),(ok,error)->{
                    if(ok){toast(L10n.tr("设备已添加"));renderAccountDevices();}
                    else toast(accountError(error));
                });
            }).show();
    }

    private void showDeviceActions(AccountApi.Device device){
        String title=device.displayName();
        new AlertDialog.Builder(this).setTitle(title)
            .setItems(new String[]{"连接","终端工具","修改设备名","从账号中移除"},(dialog,index)->{
                if(index==0){pendingDeviceAction="";pendingDeviceViewOnly=false;promptConnection(device.id);}
                else if(index==1)promptTerminal(device.id);
                else if(index==2){
                    EditText name=field("设备名",InputType.TYPE_CLASS_TEXT);name.setText(device.displayName());
                    name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(64)});
                    LinearLayout box=column();box.setPadding(dp(20),dp(12),dp(20),dp(12));box.addView(name,ui.size(-1,48));
                    new AlertDialog.Builder(this).setTitle("修改设备名").setView(box).setNegativeButton("取消",null)
                        .setPositiveButton("保存",(d,w)->account.addDevice(device.id,name.getText().toString().trim(),(ok,error)->{
                            if(ok){toast("设备名已同步到账号");refreshAccountDevices();}else toast(accountError(error));
                        })).show();
                }else confirmRemoveDevice(device);
            }).show();
    }

    private void confirmRemoveDevice(AccountApi.Device device){
        String title=device.note.isEmpty()?formatId(device.id):device.note;
        new AlertDialog.Builder(this).setTitle(L10n.tr("从账号中移除？"))
            .setMessage(L10n.format("移除后「{0}」不再出现在你的设备列表，本机的连接记录和密码会保留。",title))
            .setNegativeButton(L10n.tr("取消"),null)
            .setPositiveButton(L10n.tr("移除"),(dialog,which)->{
                if(account==null)return;
                account.removeDevice(device.id,(ok,error)->{
                    if(ok)renderAccountDevices();
                    else toast(accountError(error));
                });
            }).show();
    }

    private void refreshAccountDevices(){
        if(account==null||!account.signedIn()){openAccount();return;}
        account.refreshDevices((ok,error,devices)->{
            renderAccountDevices();
            if(!ok)toast(accountError(error));
        });
    }

    private String accountError(String code){
        if("tls".equals(code))return L10n.tr("账号服务证书校验失败");
        if("network".equals(code))return L10n.tr("无法连接账号服务，请检查网络");
        if("signed_out".equals(code))return L10n.tr("请先登录账号");
        return L10n.tr("账号服务暂时不可用");
    }

    // ---- tab 2: manual assist ---------------------------------------------

    private void assistTab(LinearLayout page){

        LinearLayout content=tabContent(page);
        content.addView(ui.pageTitle(L10n.tr("远程协助")));
        ui.gap(content,16);

        LinearLayout card=column();ui.card(card,MobileUi.RADIUS_CARD);card.setPadding(dp(18),dp(18),dp(18),dp(14));
        card.addView(ui.text(L10n.tr("远控伙伴设备"),18,true));
        ui.gap(card,8);
        TextView lede=ui.detail(L10n.tr("输入被控端的设备 ID 或 IP 地址，连接时会要求填写访问密码。"));lede.setLineSpacing(dp(4),1f);card.addView(lede);
        ui.gap(card,18);
        card.addView(ui.sectionLabel(L10n.tr("伙伴的设备 ID")));
        ui.gap(card,8);

        remote=field(L10n.tr("请输入设备 ID"),InputType.TYPE_CLASS_TEXT
                |InputType.TYPE_TEXT_VARIATION_URI|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        remote.setImeOptions(remote.getImeOptions()|android.view.inputmethod.EditorInfo.IME_FLAG_FORCE_ASCII);
        remote.setTextSize(16);remote.setTypeface(Typeface.create("sans-serif",Typeface.NORMAL));
        remote.setBackground(ui.background(SUNKEN,MobileUi.RADIUS_TILE));
        remote.setOnFocusChangeListener((view,focused)->{GradientDrawable shape=ui.background(SUNKEN,MobileUi.RADIUS_TILE);if(focused)shape.setStroke(dp(2),BLUE);view.setBackground(shape);});
        remote.setFilters(new InputFilter[]{new InputFilter.LengthFilter(160)});remote.setText(formatId(preferences.getString("lastRemote","")));
        card.addView(remote,ui.size(-1,48));
        ui.gap(card,14);

        TextView start=ui.primary(L10n.tr("开始远控"),()->promptConnection(id()));
        card.addView(start,ui.size(-1,46));
        card.addView(ui.action("终端工具 · 不打开远程画面",BLUE,()->promptTerminal(id())),ui.size(-1,48));
        Runnable update=()->{boolean ready=!id().isEmpty();start.setEnabled(ready);start.setAlpha(ready?1f:.4f);};update.run();
        remote.addTextChangedListener(new TextWatcher(){boolean editing;public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void onTextChanged(CharSequence s,int start,int before,int count){update.run();}public void afterTextChanged(Editable value){if(editing)return;String formatted=formatId(value.toString());if(!formatted.equals(value.toString())){editing=true;int cursor=remote.getSelectionStart(),digits=value.subSequence(0,Math.max(0,cursor)).toString().replaceAll("[^0-9]","").length();remote.setText(formatted);remote.setSelection(Math.min(formatted.length(),digits+Math.max(0,digits-1)/3));editing=false;}}});

        ui.gap(card,10);
        LinearLayout links=row();links.setGravity(Gravity.CENTER);
        TextView recentLink=ui.action(L10n.tr("最近连接"),BLUE,this::scrollToRecent);recentLink.setTextSize(15);
        recentLink.setPadding(dp(20),0,dp(20),0);
        links.addView(recentLink,new LinearLayout.LayoutParams(-2,dp(40)));
        View bar=new View(this);bar.setBackgroundColor(0xFFDDE1E7);links.addView(bar,ui.size(1,14));
        TextView groupLink=ui.action(L10n.tr("分组"),BLUE,this::showRecentFilter);groupLink.setTextSize(15);
        groupLink.setPadding(dp(20),0,dp(20),0);
        links.addView(groupLink,new LinearLayout.LayoutParams(-2,dp(40)));
        card.addView(links);
        content.addView(card,new LinearLayout.LayoutParams(-1,-2));

        ui.gap(content,16);
        LinearLayout recent=column();ui.card(recent,MobileUi.RADIUS_CARD);recent.setPadding(dp(16),dp(14),dp(16),dp(16));content.addView(recent,new LinearLayout.LayoutParams(-1,-2));
        JSONArray records=history.list(serverKey());recentPresence.watch(records,android.os.SystemClock.elapsedRealtime());
        LinearLayout heading=row();highlightRecent=recent;
        TextView recentTitle=ui.text(L10n.tr("最近连接"),18,true);recentTitle.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        heading.addView(recentTitle,new LinearLayout.LayoutParams(0,-2,1));
        if(!serverKey().equals(recentFilterServer)){recentFilter=null;recentFilterServer=serverKey();}
        if(records.length()>0){
            recentCount=ui.detail("");heading.addView(recentCount);
            recentFilterButton=ui.text("",13,true);recentFilterButton.setTextColor(BLUE);
            recentFilterButton.setSingleLine();recentFilterButton.setEllipsize(TextUtils.TruncateAt.END);
            recentFilterButton.setMaxWidth(dp(120));recentFilterButton.setPadding(dp(8),0,0,0);
            recentFilterButton.setGravity(Gravity.CENTER);recentFilterButton.setOnClickListener(v->showRecentFilter());
            heading.addView(recentFilterButton,ui.size(-2,40));
        }
        recent.addView(heading);
        if(records.length()==0){
            LinearLayout empty=column();empty.setGravity(Gravity.CENTER);empty.setPadding(0,dp(22),0,dp(22));recent.addView(empty,new LinearLayout.LayoutParams(-1,-2));
            empty.addView(ui.glyph("history",TERTIARY),ui.size(30,30));ui.gap(empty,12);
            TextView emptyTitle=ui.rowTitle(L10n.tr("还没有连接记录"));emptyTitle.setGravity(Gravity.CENTER);empty.addView(emptyTitle);ui.gap(empty,6);
            TextView hint=ui.detail(L10n.tr("成功连接后，这里会显示最近的远程设备。"));hint.setGravity(Gravity.CENTER);empty.addView(hint);
        }else{
            ui.gap(recent,12);ScrollView scroll=new ScrollView(this);recent.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));recentGrid=column();scroll.addView(recentGrid);
            recentGrid.addOnLayoutChangeListener((view,left,top,right,bottom,oldLeft,oldTop,oldRight,oldBottom)->{
                int width=right-left;if(width<=0)return;
                int columns=width<dp(300)?1:Math.max(2,Math.min(4,(width+dp(12))/dp(192)));
                if(columns!=recentColumns){recentColumns=columns;view.post(()->{if(view==recentGrid)renderRecentConnections();});}
            });renderRecentConnections();
        }
    }

    private void scrollToRecent(){
        if(highlightRecent==null)return;
        highlightRecent.setBackground(ui.background(BLUE_WASH,MobileUi.RADIUS_CARD));
        highlightRecent.postDelayed(()->{if(highlightRecent!=null)highlightRecent.setBackground(ui.background(CARD,MobileUi.RADIUS_CARD));},900);
        View parent=highlightRecent;while(parent.getParent() instanceof View&&!(parent.getParent() instanceof ScrollView))parent=(View)parent.getParent();
        if(parent.getParent() instanceof ScrollView)((ScrollView)parent.getParent()).smoothScrollTo(0,highlightRecent.getTop()+parent.getTop());
    }

    // ---- tab 3: profile ---------------------------------------------------

    private void profileTab(LinearLayout page){
        LinearLayout content=tabContent(page);
        ui.gap(content,4);
        boolean signedIn=account!=null&&account.signedIn();
        LinearLayout identity=row();
        FrameLayout avatar=new FrameLayout(this);avatar.setBackground(ui.background(signedIn?BLUE:0xFFC9D3E0,99));avatar.setClipToOutline(true);
        avatar.addView(ui.glyph("person",INVERSE),new FrameLayout.LayoutParams(dp(36),dp(36),Gravity.CENTER));
        identity.addView(avatar,ui.size(72,72));
        LinearLayout who=column();LinearLayout.LayoutParams whoParams=new LinearLayout.LayoutParams(0,-2,1);whoParams.leftMargin=dp(16);
        TextView name=ui.pageTitle(signedIn?account.username():L10n.tr("未登录"));
        name.setSingleLine();name.setEllipsize(TextUtils.TruncateAt.END);who.addView(name);
        ui.gap(who,6);
        LinearLayout accountLink=row();
        TextView linkText=ui.text(signedIn?L10n.tr("我的账号"):L10n.tr("登录后同步设备"),14,false);linkText.setTextColor(SECONDARY);
        accountLink.addView(linkText);
        accountLink.addView(ui.glyph("chevron",TERTIARY),ui.size(13,13));
        who.addView(accountLink);
        identity.addView(who,whoParams);
        identity.setClickable(true);identity.setFocusable(true);identity.setContentDescription(linkText.getText());
        identity.setOnClickListener(v->openAccount());
        content.addView(identity);
        ui.gap(content,20);

        LinearLayout cards=row();
        int unread=announcementInbox==null?0:announcementInbox.unread;
        cards.addView(summaryCard("devices",L10n.format("在线设备 {0}",signedIn?account.onlineCount():0),
                signedIn?L10n.format("共 {0} 台，查看全部",account.devices().size()):L10n.tr("登录后查看"),()->selectTab(0)),new LinearLayout.LayoutParams(0,-2,1));
        LinearLayout.LayoutParams noticeParams=new LinearLayout.LayoutParams(0,-2,1);noticeParams.leftMargin=dp(12);
        cards.addView(summaryCard("envelope",unread>0?L10n.format("通知公告 {0}",unread):L10n.tr("通知公告"),
                unread>0?L10n.tr("前往查看"):L10n.tr("没有新公告"),this::announcements),noticeParams);
        content.addView(cards);
        ui.gap(content,12);

        LinearLayout menu=column();ui.card(menu,MobileUi.RADIUS_CARD);content.addView(menu);
        menuRow(menu,"person",L10n.tr("我的账号"),signedIn?account.username():L10n.tr("未登录"),this::openAccount);ui.divider(menu);
        menuRow(menu,"envelope",L10n.tr("通知公告"),unread>0?L10n.format("{0} 条未读",unread):"",this::announcements);ui.divider(menu);
        menuRow(menu,"settings",L10n.tr("设置"),"",this::settings);ui.divider(menu);
        menuRow(menu,"shield",L10n.tr("隐私与授权"),preferences.getBoolean("networkConsent",false)?L10n.tr("已授权"):L10n.tr("未授权"),this::privacyPage);ui.divider(menu);
        menuRow(menu,"info",L10n.tr("关于 CrossDesk"),applicationVersion(),this::about);
        if(signedIn){ui.divider(menu);menuRow(menu,"logout",L10n.tr("退出登录"),"",this::confirmSignOut);}
        ui.gap(content,10);
        footer(content,L10n.tr("本机 ID 会在完成隐私授权后登记；远控会话只在连接期间使用网络。"));
    }

    private View summaryCard(String glyph,String title,String detail,Runnable click){
        LinearLayout card=column();ui.card(card,MobileUi.RADIUS_CARD);card.setPadding(dp(14),dp(14),dp(14),dp(14));
        LinearLayout head=row();head.addView(ui.glyph(glyph,BLUE),ui.size(19,19));
        TextView label=ui.text(title,15,true);label.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        label.setSingleLine();label.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);lp.leftMargin=dp(7);head.addView(label,lp);
        card.addView(head);
        ui.gap(card,12);
        LinearLayout foot=row();
        TextView value=ui.detail(detail);value.setSingleLine();value.setEllipsize(TextUtils.TruncateAt.END);
        foot.addView(value,new LinearLayout.LayoutParams(0,-2,1));
        foot.addView(ui.glyph("chevron",TERTIARY),ui.size(13,13));
        card.addView(foot);
        card.setMinimumHeight(dp(68));card.setClickable(true);card.setFocusable(true);
        card.setContentDescription(title+"，"+detail);
        card.setOnClickListener(v->click.run());
        return card;
    }

    private void menuRow(LinearLayout parent,String glyph,String title,String detail,Runnable click){
        LinearLayout item=row();item.setPadding(dp(16),0,dp(16),0);
        item.addView(ui.glyph(glyph,INK),ui.size(20,20));
        TextView label=ui.text(title,17,false);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);lp.leftMargin=dp(14);item.addView(label,lp);
        if(detail!=null&&!detail.isEmpty()){TextView value=ui.detail(detail);LinearLayout.LayoutParams vp=new LinearLayout.LayoutParams(-2,-2);vp.rightMargin=dp(8);item.addView(value,vp);}
        item.addView(ui.glyph("chevron",0xFFC7CBD1),ui.size(14,14));
        item.setClickable(true);item.setFocusable(true);
        item.setContentDescription(title+(detail==null||detail.isEmpty()?"":"，"+detail));
        item.setOnClickListener(v->click.run());
        parent.addView(item,ui.size(-1,50));
    }

    // ---- account ----------------------------------------------------------

    private void openAccount(){
        if(accountPage==null)return;
        accountPage.show();
    }

    private void accountChanged(){
        if(account==null)return;
        account.refreshDevices((ok,error,devices)->{
            if("home".equals(page))selectTab(tabIndex);
            else if("account".equals(page)&&accountPage!=null)accountPage.show();
        });
        if("account".equals(page)&&accountPage!=null)accountPage.show();
    }

    private void confirmSignOut(){
        new AlertDialog.Builder(this).setTitle(L10n.tr("退出登录？"))
            .setMessage(L10n.tr("退出后本机不再显示账号下的设备，连接记录和保存的密码仍保留在本机。"))
            .setNegativeButton(L10n.tr("取消"),null)
            .setPositiveButton(L10n.tr("退出登录"),(dialog,which)->{
                if(account==null)return;
                account.logout((ok,error)->{toast(L10n.tr("已退出登录"));accountChanged();});
            }).show();
    }
    private void showConnectionMessage(){
        if(pendingConnectionMessage.isEmpty()||!foreground||isFinishing()||isDestroyed())return;
        if(connectionDialog!=null)connectionDialog.dismiss();
        connectionDialog=new AlertDialog.Builder(this).setTitle(L10n.tr("连接提示")).setMessage(pendingConnectionMessage).setPositiveButton(L10n.tr("确定"),null).create();
        connectionDialog.setOnDismissListener(dialog->connectionDialog=null);
        pendingConnectionMessage="";connectionDialog.show();
    }
    private String typedId(){String value=remote==null?"":remote.getText().toString().trim();return value.matches("[0-9 ]+")?value.replace(" ",""):value;}
    private String id(){return typedId();}
    static String formatId(String value) {
        String target = value.replace(" ", "");
        return target.matches("[0-9]{1,9}") ? target.replaceAll("(.{3})(?=.)", "$1 ") : value;
    }
    private void renderRecentConnections(){
        if(recentGrid==null)return;
        JSONArray all = history.list(serverKey());
        if (recentFilter != null && !recentFilter.isEmpty() && !RecentConnections.availableGroups(all).contains(recentFilter)) {
            recentFilter = null;
        }
        JSONArray records = recentPresence.ordered(all, android.os.SystemClock.elapsedRealtime());
        if (recentFilter != null) {
            JSONArray filtered = new JSONArray();
            for (int i = 0; i < records.length(); i++) {
                JSONObject item = records.optJSONObject(i);
                Set<String> groups = RecentConnections.groups(item);
                if (recentFilter.isEmpty() ? groups.isEmpty() : groups.contains(recentFilter)) filtered.put(item);
            }
            records = filtered;
        }
        recentCount.setText(L10n.format("{0} 台设备",records.length()));
        recentFilterButton.setText(recentGroupLabel(recentFilter)+" ▾");
        recentFilterButton.setContentDescription(L10n.tr("分组")+" · "+recentGroupLabel(recentFilter));
        recentGrid.removeAllViews();previewCards.clear();
        if(records.length()==0){
            TextView empty=text(L10n.tr("该分组暂无近期连接"),14,false);
            empty.setGravity(Gravity.CENTER);empty.setTextColor(SECONDARY);recentGrid.addView(empty,ui.size(-1,72));
        }
        for(int i=0;i<records.length();i+=recentColumns){LinearLayout line=row();line.setGravity(Gravity.TOP);recentGrid.addView(line);for(int j=i;j<i+recentColumns;j++){View card=j<records.length()?recentCard(records.optJSONObject(j)):new View(this);LinearLayout.LayoutParams cell=new LinearLayout.LayoutParams(0,-2,1);if(j>i)cell.setMarginStart(dp(12));line.addView(card,cell);}ui.gap(recentGrid,12);}
    }
    private String recentGroupLabel(String filter) {
        if (filter == null) return L10n.tr("全部设备");
        return filter.isEmpty() ? L10n.tr("未分组") : filter;
    }
    private void showRecentFilter() {
        String server = serverKey();
        List<String> filters = new ArrayList<>();
        filters.add(null);
        filters.add("");
        String[] groups = RecentConnections.availableGroups(history.list(server)).toArray(new String[0]);
        java.util.Collections.addAll(filters, groups);
        String[] labels = new String[filters.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = recentGroupLabel(filters.get(i));
        AlertDialog.Builder picker = new AlertDialog.Builder(this).setTitle(L10n.tr("分组"))
            .setSingleChoiceItems(labels, filters.indexOf(recentFilter), (dialog, index) -> {
                if (!server.equals(serverKey())) return;
                recentFilter = filters.get(index);
                dialog.dismiss();
                renderRecentConnections();
            });
        if (groups.length > 0) {
            picker.setNeutralButton(L10n.tr("删除分组"), (dialog, which) ->
                new AlertDialog.Builder(this).setTitle(L10n.tr("删除分组"))
                    .setItems(groups, (list, index) -> confirmDeleteGroup(server, groups[index]))
                    .setNegativeButton(L10n.tr("取消"), null).show());
        }
        picker.show();
    }
    private void confirmDeleteGroup(String server, String group) {
        new AlertDialog.Builder(this).setTitle(group).setMessage(L10n.tr("组内设备和连接记录将保留。"))
            .setNegativeButton(L10n.tr("取消"), null)
            .setPositiveButton(L10n.tr("删除分组"), (dialog, which) -> {
                if (!server.equals(serverKey())) return;
                if (!history.deleteGroup(server, group)) toast(L10n.tr("保存失败，请重试"));
                renderRecentConnections();
            }).show();
    }
    private View recentCard(JSONObject item){
        if(item==null)return new View(this);String id=item.optString("id"),platform=item.optString("platform");
        LinearLayout card=column();ui.card(card,MobileUi.RADIUS_CARD);FrameLayout preview=new FrameLayout(this){@Override protected void onMeasure(int w,int h){super.onMeasure(w,MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(w)*9/16,MeasureSpec.EXACTLY));}};
        int color=platform.equals("windows")?0xFF316AB7:platform.equals("macos")?0xFF8057B9:platform.equals("linux")?0xFFAE642B:0xFF677587;preview.setBackgroundColor(color);
        TextView label=text(platform.equals("windows")?"Windows":platform.equals("macos")?"macOS":platform.equals("linux")?"Linux":L10n.tr("远程电脑"),19,true);label.setGravity(Gravity.CENTER);label.setTextColor(Color.WHITE);preview.addView(label,new FrameLayout.LayoutParams(-1,-1));card.addView(preview,ui.size(-1,80));
        ImageView image=new ImageView(this);image.setScaleType(ImageView.ScaleType.CENTER_CROP);image.setVisibility(View.GONE);image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);preview.addView(image,new FrameLayout.LayoutParams(-1,-1));
        String server=serverKey();Runnable load=()->{if(!image.isAttachedToWindow())return;Object binding=new Object();image.setTag(binding);image.setImageDrawable(null);image.setVisibility(View.GONE);label.setVisibility(View.VISIBLE);
            previews.load(server,id,bitmap->{if(image.getTag()!=binding||!image.isAttachedToWindow()){if(bitmap!=null)bitmap.recycle();return;}if(bitmap!=null){image.setImageBitmap(bitmap);image.setVisibility(View.VISIBLE);label.setVisibility(View.GONE);}});};previewCards.add(load);image.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){public void onViewAttachedToWindow(View view){load.run();}public void onViewDetachedFromWindow(View view){image.setTag(null);}});if(image.isAttachedToWindow())load.run();
        Runnable actions=()->showRecentActions(server,item);
        boolean dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        GradientDrawable capsule = ui.background(dark ? INK : BACKGROUND, 9);
        capsule.setStroke(Math.max(1, dp(0.75f)), dark ? 0xFF434348 : LINE);
        ImageButton more = new ImageButton(this);
        more.setImageResource(R.drawable.ic_more_horizontal);
        more.setScaleType(ImageView.ScaleType.CENTER);
        more.setBackground(new InsetDrawable(capsule, dp(9), dp(13.5f), dp(9), dp(13.5f)));
        more.setPadding(0, 0, 0, 0);
        more.setColorFilter(dark ? Color.WHITE : INK);
        more.setContentDescription(L10n.tr("更多操作"));
        more.setOnClickListener(v -> actions.run());
        preview.addView(more, new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP | Gravity.END));
        String title=RecentConnections.displayName(item);
        LinearLayout caption=column();caption.setPadding(dp(9),dp(9),dp(9),dp(9));TextView name=text(title,12,true);name.setSingleLine();name.setEllipsize(TextUtils.TruncateAt.END);caption.addView(name);ui.gap(caption,4);
        Set<String> groups=RecentConnections.groups(item);
        if(!groups.isEmpty()){
            TextView groupNames=text(TextUtils.join(" · ",groups),10,false);groupNames.setTextColor(SECONDARY);
            groupNames.setSingleLine();groupNames.setEllipsize(TextUtils.TruncateAt.END);caption.addView(groupNames);
        }
        LinearLayout details=row();TextView detail=text(id.contains(":") ? id : "ID "+id,10,false);detail.setTypeface(Typeface.create("sans-serif",Typeface.NORMAL));detail.setTextColor(SECONDARY);detail.setSingleLine();detail.setEllipsize(TextUtils.TruncateAt.END);details.addView(detail,new LinearLayout.LayoutParams(0,-2,1));
        if(item.optBoolean("remember")){View key=ui.icon("key",SECONDARY);key.setContentDescription(L10n.tr("已保存密码"));LinearLayout.LayoutParams keySize=ui.size(10,10);keySize.leftMargin=dp(4);details.addView(key,keySize);}
        boolean online=recentPresence.isOnline(id,android.os.SystemClock.elapsedRealtime());String availability=id.contains(":")?"IP":online?L10n.tr("在线"):L10n.tr("离线");TextView presence=text(availability,10,true);presence.setSingleLine();presence.setTextColor(online?GREEN:SECONDARY);LinearLayout.LayoutParams presenceSize=ui.size(-2,-2);presenceSize.leftMargin=dp(5);details.addView(presence,presenceSize);caption.addView(details);card.addView(caption);
        card.setContentDescription(L10n.tr("连接 ")+title+"，ID "+id+(item.optBoolean("remember")?L10n.tr("，已保存密码"):"")+"，"+availability);card.setClickable(true);card.setFocusable(true);card.setOnClickListener(v->promptConnection(id));
        card.setOnLongClickListener(v->{actions.run();return true;});return card;
    }
    private void showRecentActions(String server, JSONObject item) {
        String id = item.optString("id");
        String[] actions = {L10n.tr("连接"), "终端工具", L10n.tr("修改名称"), L10n.tr("修改分组"), L10n.tr("删除记录")};
        new AlertDialog.Builder(this).setTitle(RecentConnections.displayName(item)).setItems(actions, (dialog, index) -> {
            switch (index) {
                case 0: promptConnection(id); break;
                case 1: promptTerminal(id); break;
                case 2: editRecentDevice(server, item, false); break;
                case 3: editRecentDevice(server, item, true); break;
                case 4: history.delete(server, id); home(""); break;
            }
        }).show();
    }
    private void editRecentDevice(String server, JSONObject item, boolean editGroups) {
        String id = item.optString("id");
        String title = RecentConnections.displayName(item);
        LinearLayout fields = column();
        fields.setPadding(dp(22), dp(12), dp(22), 0);
        fields.addView(text(editGroups ? title + " · ID " + id : "ID " + id, 13, false));
        EditText input = field(editGroups ? L10n.tr("新建分组（可选）") : item.optString("name", id), InputType.TYPE_CLASS_TEXT);
        Set<String> selected = RecentConnections.groups(item);
        if (editGroups) {
            addGroupChoices(fields, input, selected, RecentConnections.availableGroups(history.list(server)));
        } else {
            input.setText(title);
            input.setSelectAllOnFocus(true);
        }
        fields.addView(input, ui.size(-1, 48));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(fields);
        new AlertDialog.Builder(this).setTitle(editGroups ? L10n.tr("修改分组") : L10n.tr("修改名称"))
            .setView(scroll).setNegativeButton(L10n.tr("取消"), null)
            .setPositiveButton(L10n.tr("保存"), (dialog, which) -> {
                String value = input.getText().toString().trim();
                if (editGroups) {
                    if (!value.isEmpty()) selected.add(value);
                    history.edit(server, id, null, selected);
                } else {
                    history.edit(server, id, value, null);
                }
                renderRecentConnections();
            }).show();
    }
    private void addGroupChoices(LinearLayout fields, EditText input, Set<String> selected, Set<String> groups) {
        CheckBox ungrouped = new CheckBox(this);
        ungrouped.setText(L10n.tr("未分组"));
        fields.addView(ungrouped);
        Runnable updateUngrouped = () -> ungrouped.setChecked(selected.isEmpty() && input.getText().toString().trim().isEmpty());
        List<CheckBox> choices = new ArrayList<>();
        for (String group : groups) {
            CheckBox choice = new CheckBox(this);
            choice.setText(group);
            choice.setChecked(selected.contains(group));
            choice.setOnClickListener(v -> {
                if (choice.isChecked()) selected.add(group);
                else selected.remove(group);
                updateUngrouped.run();
            });
            fields.addView(choice);
            choices.add(choice);
        }
        ungrouped.setOnClickListener(v -> {
            selected.clear();
            for (CheckBox choice : choices) choice.setChecked(false);
            input.setText("");
            updateUngrouped.run();
        });
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) { updateUngrouped.run(); }
            public void afterTextChanged(Editable s) {}
        });
        updateUngrouped.run();
    }
    private void promptConnection(String id){promptConnection(id,false);}
    private void promptConnection(String id,boolean terminal){
        if (passwordDialog != null && passwordDialog.isShowing()) return;
        if (privacyDialog != null && privacyDialog.isShowing()) return;
        if (session != null) {
            boolean same = connectedRemote.equals(id);
            if (!ready || session.isClosed()) {
                // 残留的未就绪连接不能永久阻塞入口：清理后照常进入连接流程。
                if (streamTimeout != null) mainHandler.removeCallbacks(streamTimeout);
                if (progressDialog != null) { progressDialog.dismiss(); progressDialog = null; }
                try { session.close(); } catch (Throwable ignored) {}
                session = null; ready = false; pendingPassword = "";
            } else if (same && session.toolOnly == terminal) {
                if (terminal) terminalScreen();
                else if (!(page.equals("session") && video != null)) sessionScreen(preferences.getBoolean("autoLandscape", false));
                return;
            } else {
                new AlertDialog.Builder(this).setTitle(L10n.tr("结束当前会话？"))
                    .setMessage(L10n.tr(session.toolOnly ? "当前终端会话将被断开，确定要继续吗？" : "当前远程连接将被断开，确定要继续吗？"))
                    .setNegativeButton(L10n.tr("取消"), null)
                    .setPositiveButton(L10n.tr("断开并连接"), (d, w) -> { end(""); promptConnection(id, terminal); }).show();
                return;
            }
        }
        pendingTerminal=terminal;
        if(terminal){pendingDeviceAction="";pendingDeviceViewOnly=false;}
        hideKeyboard();
        final String target = id.matches("[0-9]{9}") ? id : NativeSession.directEndpoint(id);
        if (target.isEmpty()) {
            if (remote != null) { remote.setError(L10n.tr("请输入设备 ID 或有效的 IP 地址")); remote.requestFocus(); }
            else toast(L10n.tr("请输入设备 ID 或有效的 IP 地址"));
            return;
        }
        if (remote != null && !target.equals(typedId())) remote.setText(formatId(target));
        if(!preferences.getBoolean("networkConsent",false)){consent(()->connectOrPrompt(target));return;}connectOrPrompt(target);
    }
    private void connectOrPrompt(String id){
        expectedHostKey=history.fingerprint(serverKey(),id);
        String stored;
        try{stored=history.password(serverKey(),id);}catch(Exception error){passwordSheet(id,L10n.tr("已保存密码无法读取，请重新输入"),true);return;}
        if(!stored.isEmpty()){rememberPassword=true;begin(id,stored,true);return;}
        boolean remember=history.remembersPassword(serverKey(),id);
        passwordSheet(id,remember?L10n.tr("已保存的密码未能保留，请重新输入一次"):"",remember);
    }
    private void consent(Runnable accepted){
        if(privacyDialog!=null&&privacyDialog.isShowing())return;
        Dialog dialog=new PrivacyConsentDialog(this,ui,()->{
            preferences.edit().putBoolean("networkConsent",true).apply();appUpdates.setEnabled(foreground);renderSignaling();ensureSignaling();accepted.run();
        });
        privacyDialog=dialog;dialog.setOnDismissListener(d->{if(privacyDialog==dialog)privacyDialog=null;});dialog.show();
    }
    private void passwordSheet(String id,String error,boolean rememberDefault){
        Dialog dialog=new Dialog(this);passwordDialog=dialog;LinearLayout sheet=column();sheet.setPadding(dp(22),dp(10),dp(22),dp(22));sheet.setBackground(ui.background(BACKGROUND,16));
        View handle=new View(this);handle.setBackground(ui.background(LINE_STRONG,3));LinearLayout.LayoutParams hp=ui.size(36,5);hp.gravity=Gravity.CENTER;sheet.addView(handle,hp);ui.gap(sheet,20);
        LinearLayout header=row(),titles=column();titles.addView(text(L10n.tr("连接远程桌面"),22,true));ui.gap(titles,5);TextView subtitle=text(id.contains(":") ? id : L10n.format("对端 ID  {0}",id),15,false);subtitle.setTextColor(SECONDARY);titles.addView(subtitle);header.addView(titles,new LinearLayout.LayoutParams(0,-2,1));header.addView(ui.iconButton("close",L10n.tr("关闭"),dialog::dismiss),ui.size(36,36));sheet.addView(header);ui.gap(sheet,18);
        LinearLayout passwordRow=row();ui.card(passwordRow,MobileUi.RADIUS_TILE);EditText password=field(L10n.tr(id.contains(":") ? "IP 直连密码" : "访问密码"),InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);password.setBackgroundColor(Color.TRANSPARENT);passwordRow.addView(password,new LinearLayout.LayoutParams(0,dp(50),1));
        View eye=ui.iconButton("eye",L10n.tr("显示密码"),()->{boolean hidden=password.getTransformationMethod()!=null;password.setTransformationMethod(hidden?null:PasswordTransformationMethod.getInstance());password.setSelection(password.length());});passwordRow.addView(eye,ui.size(44,44));sheet.addView(passwordRow);ui.gap(sheet,18);
        LinearLayout save=row(),saveText=column();saveText.addView(text(L10n.tr("保存密码"),15,true));ui.gap(saveText,3);TextView security=text(L10n.tr("密码将加密保存在本机 Android Keystore 中"),11,false);security.setTextColor(SECONDARY);saveText.addView(security);save.addView(saveText,new LinearLayout.LayoutParams(0,-2,1));Switch remember=new Switch(this);remember.setContentDescription(L10n.tr("保存密码"));save.addView(remember);sheet.addView(save);
        remember.setChecked(rememberDefault);
        ui.gap(sheet,18);TextView connect=ui.primary(L10n.tr("连接"),()->{
            if (!dialog.isShowing() || session != null) return;
            String secret=password.getText().toString();if(secret.isEmpty()||secret.length()>128||secret.contains("@")||(id.contains(":")&&!secret.matches("[a-zA-Z0-9]{6}"))){password.setError(L10n.tr("请输入有效访问密码"));return;}
            rememberPassword=remember.isChecked();password.setText("");dialog.dismiss();begin(id,secret);
        });connect.setContentDescription(L10n.tr("确认连接"));sheet.addView(connect,ui.size(-1,48));
        ScrollView scroll=new ScrollView(this);scroll.addView(sheet);
        // This floating dialog uses window-managed IME resizing on all supported APIs.
        @SuppressWarnings("deprecation") int resizeMode=WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
        dialog.setContentView(scroll);Window window=dialog.getWindow();if(window!=null){window.setBackgroundDrawableResource(android.R.color.transparent);window.setSoftInputMode(resizeMode);window.setDimAmount(.22f);}dialog.show();sizePasswordDialog();password.requestFocus();if(!error.isEmpty())password.setError(error);
        dialog.setOnDismissListener(d->{password.setText("");if(passwordDialog==dialog)passwordDialog=null;});
    }
    private void sizePasswordDialog(){
        if(passwordDialog==null||passwordDialog.getWindow()==null)return;
        int width=getResources().getConfiguration().screenWidthDp;
        Window window=passwordDialog.getWindow();window.setLayout(width>=600?dp(Math.min(520,width-48)):-1,-2);
        window.setGravity(width>=600?Gravity.CENTER:Gravity.BOTTOM);
    }
    private String expectedHostKey = "";
    private void begin(String id,String secret){begin(id,secret,false);}
    private void begin(String id,String secret,boolean saved){
        if (session != null) return;
        try{startSession(id,secret,saved);}catch(Throwable error){CrossDeskApplication.log(error);if(session!=null){session.close();session=null;}if(progressDialog!=null){progressDialog.dismiss();progressDialog=null;}toast(L10n.tr("连接失败：")+error);}
    }
    private void startSession(String id,String secret,boolean saved){
        videoWidth=videoHeight=0;enteredPictureInPicture=false;
        if(streamTimeout!=null)mainHandler.removeCallbacks(streamTimeout);streamSettings=new RemoteStreamSettings();systemStateRequested=false;systemOperations.clear();pendingSystemActions.clear();pendingSystemValues.clear();lastSyncedClipboard="";
        pictureInPicture.disconnect();updatePictureInPicture();
        remoteServiceAvailable=false;displayRestored=false;receivedFile=null;
        resetRemoteVersionCheck();
        sessionDefaults = defaultsForDevice(id);
        resetVideoSettings();
        previewCapture=previews.begin(serverKey(),id);previewCopying=false;previewAttempts=0;
        connectedRemote=id;pendingPassword=rememberPassword?secret:"";ready=false;muted=sessionPreferences.getBoolean("muted",false);selectedDisplay=Math.max(0,preferences.getInt("selectedDisplay",0));hostPlatform="";remoteClipboard="";displays=new JSONArray();preferences.edit().putString("lastRemote",id).apply();
        if (!id.contains(":")) {
            ensureSignaling();
            if(signaling==null){pendingPassword="";toast(L10n.tr("请先完成联网授权"));return;}
        }
        session=new NativeSession(this,host,port,id,secret,this);
        session.toolOnly=pendingTerminal;
        if(session.toolOnly)muted=true;
        session.audioEnabled(!muted);
        session.viewOnly(pendingDeviceViewOnly||sessionPreferences.getBoolean("viewOnly",false));
        session.expectedKey=expectedHostKey;session.savedCredential=saved;
        showProgress();
        session.start();
        if(signalState==1)session.connectAs(localIdentity);
    }
    private void showProgress(){
        Dialog dialog=new Dialog(this);progressDialog=dialog;
        if(pendingTerminal){
            // Reference 19524: small dark toast-like card, spinner + one line, no buttons.
            LinearLayout card=column();card.setGravity(Gravity.CENTER_HORIZONTAL);
            card.setBackground(ui.background(0xF0101014,14));card.setPadding(dp(30),dp(22),dp(30),dp(22));
            ProgressBar spinner=new ProgressBar(this);spinner.setIndeterminateTintList(ColorStateList.valueOf(Color.WHITE));card.addView(spinner,ui.size(30,30));ui.gap(card,12);
            TextView title=text(L10n.tr("正在创建终端会话"),15,true);title.setTextColor(Color.WHITE);title.setGravity(Gravity.CENTER);card.addView(title);
            dialog.setContentView(card);dialog.setCanceledOnTouchOutside(false);dialog.setOnCancelListener(d->end(""));
            Window w=dialog.getWindow();if(w!=null){w.setBackgroundDrawableResource(android.R.color.transparent);w.setDimAmount(0);w.setLayout(dp(240),-2);}dialog.show();return;
        }
        LinearLayout card=column();ui.card(card,20);card.setGravity(Gravity.CENTER_HORIZONTAL);LinearLayout body=column();body.setGravity(Gravity.CENTER);body.setPadding(dp(26),dp(24),dp(26),dp(20));
        ProgressBar spinner=new ProgressBar(this);spinner.setIndeterminateTintList(ColorStateList.valueOf(BLUE));body.addView(spinner,ui.size(34,34));ui.gap(body,14);TextView title=text(L10n.tr("正在连接"),20,true);title.setGravity(Gravity.CENTER);body.addView(title);ui.gap(body,6);status=text(L10n.tr(connectedRemote.contains(":") ? "正在建立安全连接…" : "正在连接信令服务器…"),14,false);status.setGravity(Gravity.CENTER);status.setTextColor(SECONDARY);status.setMinHeight(dp(36));body.addView(status);card.addView(body,ui.size(-1,-2));ui.divider(card);card.addView(ui.action(L10n.tr("取消连接"),RED,()->end("")),ui.size(-1,46));
        dialog.setContentView(card);dialog.setCanceledOnTouchOutside(false);dialog.setOnCancelListener(d->end(""));Window w=dialog.getWindow();if(w!=null){w.setBackgroundDrawableResource(android.R.color.transparent);w.setDimAmount(.08f);}dialog.show();if(w!=null)w.setLayout(dp(292),-2);
    }
    private void sessionScreen(boolean autoLandscape){
        installRoot("session",true);sessionAutoLandscape=autoLandscape;remoteOrientation.begin(autoLandscape,!isTablet()&&!isInMultiWindowMode());applySessionRotation(sessionPreferences.getInt("sessionRotation",0));video=new RemoteVideoView(this,session);video.setRelative(preferences.getBoolean("relativeMouse",true));
        video.setMouseBarFollowsPointer(sessionDefaults.getBoolean(MOUSE_BAR_FOLLOWS_POINTER, false));
        video.setFixedPicture(sessionDefaults.getBoolean(FIXED_PICTURE, false));
        VirtualMousePreference virtualMousePreference = new VirtualMousePreference(sessionDefaults);
        // Session content fills the immersive window; only optional camera cutout
        // insets remain. Video and touch share exactly the same viewport.
        safeArea.addView(video,0,new FrameLayout.LayoutParams(-1,-1));
        controls=new SessionControls(this,ui,video::setKeyboardInset,new SessionControls.Actions(){
            public void disconnect(){confirmDisconnect();}public void display(){selectDisplay();}public void clipboard(){MainActivity.this.clipboard();}
            public void sendFile(){chooseFile();}public void saveFile(){saveReceivedFile();}public void secureAttention(){MainActivity.this.secureAttention();}
             public void terminal(){toast(L10n.tr("终端工具请从设备列表或最近连接中独立打开，避免中断当前远程桌面。"));}
            public void releasePhysicalKeys(){ releaseKeys(); }
            public void togglePrivacy(){if(ready&&session!=null)session.togglePrivacy();}
            public void key(int code){sendKeyChord(code);}
            public boolean textEdit(int count,String value){return sendTextEdit(count,value);}
            public void chord(int code,int[] modifiers){sendKeyChord(code,modifiers);}public void shortcut(int code){MainActivity.this.shortcut(code);}public void text(String value){sendText(value);}
            public void mute(){muted=!muted;sessionPreferences.edit().putBoolean("muted",muted).apply();if(session!=null){if(streamSettings.active||streamSettings.pending)updateStreamSettings(streamSettings.pending?streamSettings.bitrate:streamSettings.appliedBitrate,videoSettings.selection);else session.audioEnabled(!muted);}controls.setMuted(muted);}
            public void mappedKey(int code,boolean down){if(ready&&session!=null)session.key(code,down);}
            public void localControlsOpened(){releaseKeys();if(video!=null)video.releaseMouse();}
            public void mappedPointer(int flag,int wheel){if(video!=null)video.mouseInput.mapped(flag,wheel);}
            public void systemAction(String operation,boolean enabled){requestSystemAction(operation,enabled);}
            public void streamBitrate(int megabits){updateStreamSettings(megabits,videoSettings.selection);}
            public void sessionOption(String key,boolean value){applySessionOption(key,value);}
            public void sessionValue(String key,float value){if(video!=null){if(key.equals("viewportScale"))video.post(()->video.setViewportScale(value));else if(key.startsWith("view3d"))applyView3d();else video.setSensitivity(sessionPreferences.getFloat("sensitivityX",1f),sessionPreferences.getFloat("sensitivityY",1f));}}
            public void rotateScreen(){rotateSessionScreen();}
            public void pictureInPicture(){enterRemotePictureInPicture();}
            public void fullscreen(){fullscreen=!fullscreen;sessionPreferences.edit().putBoolean("fullscreen",fullscreen).apply();applySystemBars(true);if(safeArea!=null)safeArea.requestApplyInsets();}
            public void mouse(){boolean relative=!preferences.getBoolean("relativeMouse",true);preferences.edit().putBoolean("relativeMouse",relative).apply();video.setRelative(relative);controls.setRelative(relative);}
            public void virtualMouse(){controls.setVirtualMouseVisible(virtualMousePreference.toggle());}
            public void displayResolution(RemoteDisplayResolutions.Mode mode){updateDisplayResolution(mode);}
            public void videoSettings(int field,int value){RemoteVideoSettings.Values old=MainActivity.this.videoSettings.selection;RemoteVideoSettings.Values requested=new RemoteVideoSettings.Values(field==0?value:old.quality,field==1?value:old.frameRate,field==2?value:old.preference);int saveFields=field==0?RemoteVideoSettings.SAVE_QUALITY:field==1?RemoteVideoSettings.SAVE_FRAME_RATE:RemoteVideoSettings.SAVE_PREFERENCE;updateVideoSettings(requested,saveFields);}
            public void retryVideoSettings(){if(videoSettings.failed)updateVideoSettings(videoSettings.lastRequested,videoSettings.lastSaveFields);}
        });controls.setHostPlatform(hostPlatform);controls.setRelative(preferences.getBoolean("relativeMouse",true));controls.setMuted(muted);controls.videoSettings(videoSettings);controls.displayResolutions(displayResolutions,selectedDisplay);root.addView(controls,new LinearLayout.LayoutParams(-1,-1));getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        video.setTouchDisplay(selectedDisplay);video.setTabletTouch(sessionPreferences.getBoolean("tabletTouch",true));controls.setTouchSupported(session.supportsNativeTouch());controls.attachFrameRateView(video);
        controls.setVirtualMouseVisible(virtualMousePreference.visible());
        controls.attachGamePad(session,video,sessionDefaults);
        video.videoBottomChanged=controls::videoBottomChanged;
        controls.attachMouseBar(safeArea,safeArea.indexOfChild(root),new VirtualMouseBar(new MobileUi(this,.83f),video.mouseInput));
        controls.setMouseAnchorListener((px,py,visible,send,dy,clearance)->{if(video!=null)video.widgetAnchor(px,py,visible,send,dy,clearance);});
        privacyChanged();
        video.remoteFocusChanged=()->{if(controls!=null)controls.resetKeyboardContext();};
        controls.requestApplyInsets();
        video.addOnLayoutChangeListener((view,left,top,right,bottom,oldLeft,oldTop,oldRight,oldBottom)->{
            if(!pictureInPictureUi&&!isInPictureInPictureMode())updatePictureInPicture();
        });
        pictureInPicture.connected();updatePictureInPicture();
    }
    private boolean mappingSessionActive;
    private void applyView3d(){
        if(video==null)return;
        video.setView3d(mappingSessionActive&&sessionPreferences.getBoolean("view3dEnabled",false),(int)sessionPreferences.getFloat("view3dMode",0f),
            sessionPreferences.getBoolean("view3dRightHalf",false),sessionPreferences.getFloat("view3dSensitivityX",1f),
            sessionPreferences.getFloat("view3dSensitivityY",1f),sessionPreferences.getBoolean("view3dDisableClicks",false));
    }
    private void applySessionOption(String key,boolean value){
        if(key.equals("mappingActive")){mappingSessionActive=value;applyView3d();}
        if(key.startsWith("view3d"))applyView3d();
        if(key.equals("viewOnly")&&session!=null){
            releaseKeys();if(controls!=null){controls.closeKeyboard();controls.cancelMouseInput();}if(video!=null)video.releaseMouse();session.viewOnly(value);
        }
        if(video!=null){
            if(key.equals("pinchZoom"))video.setPinchEnabled(value);
            if(key.equals("tabletTouch"))video.setTabletTouch(value);
            if(key.equals("disableClicks"))video.setClicksEnabled(!value);
            if(key.equals("rightHalfTouch"))video.setRightHalfTouch(value);
        }
        if(key.equals("avoidCutout")&&safeArea!=null)safeArea.requestApplyInsets();
        if(key.equals("clipboardSync")&&value)syncLocalClipboard();
    }
    private void confirmDisconnect(){disconnectDialog=new AlertDialog.Builder(this).setTitle(L10n.tr("断开远程连接？")).setMessage(L10n.tr("断开后将返回首页")).setNegativeButton(L10n.tr("取消"),null).setPositiveButton(L10n.tr("断开连接"),(d,w)->end("")).show();}
    private void end(String reason){
        releaseKeys();
        if(streamTimeout!=null)mainHandler.removeCallbacks(streamTimeout);pendingSystemActions.clear();pendingSystemValues.clear();
        if(quickCatalogReadyCheck!=null)mainHandler.removeCallbacks(quickCatalogReadyCheck);quickCatalogReadyCheck=null;quickCatalogWaitingDevice="";pendingQuickAppOps.clear();pendingQuickCatalogDevices.clear();
        dismissPrivacyUnlockDialog();
        remoteOrientation.end();
        if(backgroundSession!=null){BackgroundSession retained=backgroundSession;backgroundSession=null;retained.detach(this);retained.finish(reason);}
        boolean closeWindow=isInPictureInPictureMode();
        pictureInPicture.disconnect();updatePictureInPicture();
        if(controls!=null)controls.cancelMouseInput();if(video!=null)video.releaseMouse();
        mainHandler.removeCallbacks(documentTimeout);documentSession=null;documentToSave=null;receivedFile=null;remoteServiceAvailable=false;
        resetRemoteVersionCheck();
        sessionDefaults = preferences;
        resetVideoSettings();
        previewCapture=null;previewCopying=false;
        if(progressDialog!=null){progressDialog.dismiss();progressDialog=null;}
        if(session!=null){session.close();session=null;}
        if(!foreground)stopSignaling();
        pendingPassword="";remoteClipboard="";hostPlatform="";displays=new JSONArray();ready=false;mappingSessionActive=false;video=null;controls=null;getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if(closeWindow){finish();return;}
        home(reason);
        appUpdates.checkNow();
    }
    private LinearLayout settingsGroup(LinearLayout parent,String title){
        TextView heading=ui.sectionLabel(title);heading.setPadding(dp(2),0,0,dp(8));parent.addView(heading);
        LinearLayout group=column();group.setBackground(ui.outlined(CARD,LINE_STRONG,16));
        parent.addView(group,new LinearLayout.LayoutParams(-1,-2));return group;
    }
    private void settingsControl(LinearLayout parent,String title,String hint,View control){
        LinearLayout item=row();item.setGravity(Gravity.CENTER_VERTICAL);item.setMinimumHeight(dp(hint.isEmpty()?56:72));
        item.setPadding(dp(16),dp(12),dp(16),dp(12));
        LinearLayout labels=column();labels.addView(ui.text(title,15,false));
        if(!hint.isEmpty()){ui.gap(labels,4);TextView help=ui.detail(hint);help.setTextSize(12);help.setLineSpacing(dp(2),1);labels.addView(help);}
        LinearLayout.LayoutParams textParams=new LinearLayout.LayoutParams(0,-2,1);textParams.setMarginEnd(dp(16));item.addView(labels,textParams);
        control.setContentDescription(title);control.setMinimumHeight(dp(48));
        FrameLayout slot=new FrameLayout(this);
        slot.addView(control,new FrameLayout.LayoutParams(control instanceof Switch?-2:-1,-2,Gravity.END|Gravity.CENTER_VERTICAL));
        item.addView(slot,new LinearLayout.LayoutParams(dp(control instanceof Switch?52:112),dp(48)));
        parent.addView(item,new LinearLayout.LayoutParams(-1,-2));
    }
    private void settingsDivider(LinearLayout group){
        View line=ui.hairline();LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,dp(1));lp.setMargins(dp(16),0,dp(16),0);group.addView(line,lp);
    }
    private View settingsValue(String value,Runnable action){
        LinearLayout row=ui.row();row.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        TextView label=ui.text(value,13,false);label.setTextColor(BLUE);label.setSingleLine();label.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(label,new LinearLayout.LayoutParams(0,-2,1));
        LinearLayout.LayoutParams iconParams=ui.size(16,16);iconParams.setMarginStart(dp(8));row.addView(ui.glyph("chevron",SECONDARY),iconParams);
        row.setMinimumHeight(dp(48));row.setOnClickListener(v->action.run());row.setFocusable(true);return row;
    }
    private void settingsLink(LinearLayout parent,String title,String detail,String value,Runnable action){
        settingsControl(parent,title,detail,settingsValue(value,action));
        View item=parent.getChildAt(parent.getChildCount()-1);item.setOnClickListener(v->action.run());item.setFocusable(true);
    }
    private void settingsChoice(LinearLayout parent,String title,String hint,String[] labels,int[] values,int current,String key){
        int selected=0;for(int i=0;i<values.length;i++)if(values[i]==current)selected=i;
        final int initial=selected;
        settingsLink(parent,title,hint,labels[selected],()->new AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(labels,initial,(dialog,index)->{
            if(key.equals("relativeMouse"))preferences.edit().putBoolean(key,values[index]==1).apply();
            else preferences.edit().putInt(key,values[index]).apply();
            dialog.dismiss();settings();
        }).setNegativeButton("取消",null).show());
    }
    private void editSignalServer(){
        boolean custom=!host.equals(DEFAULT_HOST)||port!=DEFAULT_PORT;
        LinearLayout box=column();box.setPadding(dp(20),dp(12),dp(20),dp(12));
        EditText address=field("服务器地址",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        EditText number=field("端口",InputType.TYPE_CLASS_NUMBER);address.setText(host);number.setText(String.valueOf(port));
        box.addView(ui.detail("使用 HTTPS 信令服务器，保留证书校验。"));ui.gap(box,12);
        box.addView(address,ui.size(-1,48));ui.gap(box,12);box.addView(number,ui.size(-1,48));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("信令服务器").setView(box).setNegativeButton("取消",null)
            .setNeutralButton("恢复默认",(d,w)->{host=DEFAULT_HOST;port=DEFAULT_PORT;preferences.edit().putString("host",host).putInt("port",port).apply();ensureSignaling();settings();})
            .setPositiveButton("保存",null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{if(saveServer(address,number)){dialog.dismiss();hideKeyboard();settings();}}));dialog.show();
    }
    private SharedPreferences defaultsForDevice(String id) {
        SharedPreferences profile = history.deviceProfile(serverKey(), id);
        return profile.getBoolean("enabled", false) ? profile : preferences;
    }

    private void showProfileSelector(LinearLayout content, JSONObject device) {
        JSONArray recent = history.list(serverKey());
        if (recent.length() == 0) return;
        LinearLayout section = section(content, L10n.tr("会话设置"));
        String global = L10n.tr("全局默认设置");
        String label = device == null ? global : RecentConnections.displayName(device);
        section.addView(ui.action(label, BLUE, () -> {
            List<String> labels = new ArrayList<>();
            List<JSONObject> devices = new ArrayList<>();
            labels.add(global);
            devices.add(null);
            for (int index = 0; index < recent.length(); index++) {
                JSONObject item = recent.optJSONObject(index);
                if (item == null || item.optString("id").isEmpty()) continue;
                String id = item.optString("id"), name = RecentConnections.displayName(item);
                labels.add(name.equals(id) ? id : name + " · " + id);
                devices.add(item);
            }
            new AlertDialog.Builder(this).setTitle(L10n.tr("会话设置"))
                    .setItems(labels.toArray(new String[0]), (dialog, index) -> {
                        if (index == 0) settings(); else deviceSettings(devices.get(index));
                    }).show();
        }));
    }

    private void deviceSettings(JSONObject device) {
        LinearLayout content = formPage("device-settings", L10n.tr("会话设置"), this::settings);
        showProfileSelector(content, device);
        SharedPreferences profile = history.deviceProfile(serverKey(), device.optString("id"));
        Switch custom = new Switch(this);
        custom.setText(L10n.tr("使用设备专属设置"));
        custom.setChecked(profile.getBoolean("enabled", false));
        section(content, "").addView(custom);
        if (custom.isChecked()) sessionSettings(content, profile);
        custom.setOnCheckedChangeListener((button, enabled) -> {
            SharedPreferences.Editor edit = profile.edit().clear();
            if (enabled) {
                edit.putBoolean("enabled", true);
                for (String key : new String[]{"relativeMouse", VirtualMousePreference.KEY, MOUSE_BAR_FOLLOWS_POINTER,
                        "gameMode", "nativeTouch", FIXED_PICTURE}) {
                    if (preferences.contains(key)) edit.putBoolean(key, preferences.getBoolean(key, false));
                }
                for (String key : new String[]{"videoPreference", RemoteVideoSettings.DEFAULT_QUALITY,
                        RemoteVideoSettings.DEFAULT_FRAME_RATE}) {
                    if (preferences.contains(key)) edit.putInt(key, preferences.getInt(key, 0));
                }
            }
            edit.apply();
            deviceSettings(device);
        });
    }

    private void addModeSwitch(LinearLayout section, String label, SharedPreferences defaults, String key, boolean defaultValue) {
        Switch toggle = new Switch(this);
        toggle.setText(label);
        toggle.setChecked(defaults.getBoolean(key, defaultValue));
        toggle.setOnCheckedChangeListener((button, checked) -> defaults.edit().putBoolean(key, checked).apply());
        section.addView(toggle, ui.size(-1, 44));
    }

    private void sessionSettings(LinearLayout content, SharedPreferences defaults) {
        VirtualMousePreference virtualMousePreference = new VirtualMousePreference(defaults);
        LinearLayout mouse=section(content,L10n.tr("鼠标控制"),MobileUi.SETTINGS_CARD_RADIUS);mouse.setPadding(dp(12),dp(12),dp(12),dp(12));boolean relative=defaults.getBoolean("relativeMouse",true);
        mouse.addView(text(L10n.tr("控制模式"),14,false));
        ui.gap(mouse,5);
        mouse.addView(segments(new String[]{L10n.tr("相对位置"),L10n.tr("绝对位置")},relative?0:1,true,index->defaults.edit().putBoolean("relativeMouse",index==0).apply()));
        ui.gap(mouse,12);
        mouse.addView(text(L10n.tr("虚拟鼠标"),14,false));
        ui.gap(mouse,5);
        mouse.addView(segments(new String[]{L10n.tr("显示"),L10n.tr("隐藏")},virtualMousePreference.visible()?0:1,true,
                index->virtualMousePreference.setVisible(index==0)));
        addModeSwitch(mouse, L10n.tr("虚拟鼠标按键跟随指针"), defaults, MOUSE_BAR_FOLLOWS_POINTER, false);
        addModeSwitch(mouse, L10n.tr("游戏模式"), defaults, "gameMode", false);
        addModeSwitch(mouse, L10n.tr("原生触控"), defaults, "nativeTouch", false);
        LinearLayout panning = section(content, L10n.tr("光标贴边时画面行为"), MobileUi.SETTINGS_CARD_RADIUS,
                L10n.tr("两种模式都可以用双指拖动画面。"));
        panning.setPadding(dp(12), dp(12), dp(12), dp(12));
        SegmentedControl edgeMode = segments(new String[]{L10n.tr("自动平移"), L10n.tr("保持原位")},
                defaults.getBoolean(FIXED_PICTURE, false) ? 1 : 0, true,
                index -> defaults.edit().putBoolean(FIXED_PICTURE, index == 1).apply());
        edgeMode.enableSliding();
        panning.addView(edgeMode);
        LinearLayout picture=section(content,L10n.tr("画面偏好"),MobileUi.SETTINGS_CARD_RADIUS);picture.setPadding(dp(12),dp(12),dp(12),dp(12));int preference=Math.max(0,Math.min(2,defaults.getInt("videoPreference",1)));
        picture.addView(text(L10n.tr("偏好模式"),14,false));
        picture.addView(segments(RemoteVideoSettings.preferences(),preference,true,index->defaults.edit().putInt("videoPreference",index).apply()));
        ui.gap(picture, 12);
        picture.addView(text(L10n.tr("画面质量"), 14, false));
        RemoteVideoSettings videoDefaults = loadVideoDefaults(defaults);
        String[] qualities = {L10n.tr("低"), L10n.tr("中"), L10n.tr("高")};
        int recommended = videoDefaults.recommendedQuality;
        qualities[recommended] = L10n.format("{0}（推荐）", qualities[recommended]);
        SegmentedControl qualityPicker = segments(qualities, videoDefaults.selection.quality, true,
                index -> defaults.edit().putInt(RemoteVideoSettings.DEFAULT_QUALITY, index).apply());
        TextView recommendedChoice = (TextView) qualityPicker.getChildAt(recommended);
        recommendedChoice.setSingleLine(false);
        recommendedChoice.setMaxLines(2);
        picture.addView(qualityPicker);
        ui.gap(picture, 12);
        picture.addView(text(L10n.tr("画面采集帧率"), 14, false));
        List<Integer> rates = Arrays.asList(30, 60, 120, 144);
        picture.addView(segments(new String[]{"30 fps", "60 fps", "120 fps", "144 fps"},
                rates.indexOf(videoDefaults.selection.frameRate), true,
                index -> defaults.edit().putInt(RemoteVideoSettings.DEFAULT_FRAME_RATE, rates.get(index)).apply()));
        ui.gap(content, 28);
    }

    private void settings(){
        LinearLayout content=formPage("settings",L10n.tr("设置"),()->home(""));
        TextView intro=ui.detail("设置自动保存。默认画质与帧率将在下次连接时应用，当前会话仍可单独调整。");
        intro.setLineSpacing(dp(3),1f);content.addView(intro);ui.gap(content,16);
        LinearLayout videoDefaults=settingsGroup(content,"默认画面");
        int quality=preferences.getInt("defaultVideoQuality",-1);
        settingsChoice(videoDefaults,"画面质量","高画质需要更多带宽。",
            new String[]{"自动（按屏幕）","低","中","高"},new int[]{-1,0,1,2},quality,"defaultVideoQuality");
        settingsDivider(videoDefaults);
        settingsChoice(videoDefaults,"画面采集帧率","实际帧率受网络与性能影响。",
            new String[]{"30 fps","60 fps","120 fps","144 fps"},new int[]{30,60,120,144},preferences.getInt("defaultCaptureFrameRate",30),"defaultCaptureFrameRate");
        settingsDivider(videoDefaults);
        settingsChoice(videoDefaults,"画面偏好","选择清晰度或流畅度优先。",
            RemoteVideoSettings.preferences(),new int[]{0,1,2},preferences.getInt("videoPreference",1),"videoPreference");
        ui.gap(content,20);
        LinearLayout input=settingsGroup(content,"操作与方向");
        settingsChoice(input,"鼠标控制","相对：触控板；绝对：点按定位。",
            new String[]{"相对位置","绝对位置"},new int[]{1,0},preferences.getBoolean("relativeMouse",true)?1:0,"relativeMouse");
        settingsDivider(input);
        Switch autoLandscape=new Switch(this);autoLandscape.setChecked(preferences.getBoolean("autoLandscape",false));
        settingsControl(input,"连接后锁定横屏","仅影响手机；平板和多窗口不受影响。",autoLandscape);
        autoLandscape.setOnCheckedChangeListener((button,checked)->preferences.edit().putBoolean("autoLandscape",checked).apply());
        settingsDivider(input);
        settingsLink(input,"会话设置（按设备）","为单台设备保存独立的画质、鼠标与画面设置。","按设备",this::sessionProfiles);
        settingsDivider(input);
        Switch virtualMouseSwitch=new Switch(this);virtualMouseSwitch.setChecked(new VirtualMousePreference(preferences).visible());
        settingsControl(input,"虚拟鼠标","在远端画面内显示可拖动的虚拟鼠标条。",virtualMouseSwitch);
        virtualMouseSwitch.setOnCheckedChangeListener((button,checked)->new VirtualMousePreference(preferences).setVisible(checked));
        settingsDivider(input);
        Switch mouseFollowSwitch=new Switch(this);mouseFollowSwitch.setChecked(preferences.getBoolean(MOUSE_BAR_FOLLOWS_POINTER,false));
        settingsControl(input,"虚拟鼠标跟随指针","虚拟鼠标条跟随指针位置移动。",mouseFollowSwitch);
        mouseFollowSwitch.setOnCheckedChangeListener((button,checked)->preferences.edit().putBoolean(MOUSE_BAR_FOLLOWS_POINTER,checked).apply());
        settingsDivider(input);
        Switch fixedPictureSwitch=new Switch(this);fixedPictureSwitch.setChecked(preferences.getBoolean(FIXED_PICTURE,false));
        settingsControl(input,"光标贴边时保持画面","开启后光标贴边不自动平移画面，可用双指拖动。",fixedPictureSwitch);
        fixedPictureSwitch.setOnCheckedChangeListener((button,checked)->preferences.edit().putBoolean(FIXED_PICTURE,checked).apply());
        settingsDivider(input);
        Switch gameModeSwitch=new Switch(this);gameModeSwitch.setChecked(preferences.getBoolean("gameMode",false));
        settingsControl(input,"游戏模式","为触控映射启用游戏模式的灵敏度与虚拟鼠标行为。",gameModeSwitch);
        gameModeSwitch.setOnCheckedChangeListener((button,checked)->preferences.edit().putBoolean("gameMode",checked).apply());
        settingsDivider(input);
        Switch nativeTouchSwitch=new Switch(this);nativeTouchSwitch.setChecked(preferences.getBoolean("nativeTouch",false));
        settingsControl(input,"原生触控","将本机触控作为多点触控事件直接发送到远端。",nativeTouchSwitch);
        nativeTouchSwitch.setOnCheckedChangeListener((button,checked)->preferences.edit().putBoolean("nativeTouch",checked).apply());
        settingsDivider(input);
        Switch rightCtrlSwitch=new Switch(this);rightCtrlSwitch.setChecked(preferences.getBoolean(RIGHT_CTRL_AS_WIN,false));
        settingsControl(input,"右 Ctrl 替代远端 Win 键","仅在前台远控时替代应用收到的实体按键。",rightCtrlSwitch);
        rightCtrlSwitch.setOnCheckedChangeListener((button,checked)->{preferences.edit().putBoolean(RIGHT_CTRL_AS_WIN,checked).apply();physicalKeyboard.setRightCtrlAsWin(checked);});
        settingsDivider(input);
        Switch altCapsSwitch=new Switch(this);altCapsSwitch.setChecked(preferences.getBoolean(ALT_CAPS_AS_ALT_TAB,false));
        settingsControl(input,"Alt+Caps Lock 替代 Alt+Tab","仅在前台远控时生效；本机 Caps Lock 状态仍可能改变。",altCapsSwitch);
        altCapsSwitch.setOnCheckedChangeListener((button,checked)->{preferences.edit().putBoolean(ALT_CAPS_AS_ALT_TAB,checked).apply();physicalKeyboard.setAltCapsAsAltTab(checked);});
        ui.gap(content,20);
        LinearLayout server=settingsGroup(content,"网络与信令");boolean custom=!host.equals(DEFAULT_HOST)||port!=DEFAULT_PORT;
        settingsLink(server,"信令服务器",host+":"+port,custom?"自定义":"默认",this::editSignalServer);
        settingsDivider(server);
        LinearLayout connectionInfo=column();connectionInfo.setPadding(dp(16),dp(12),dp(16),dp(12));server.addView(connectionInfo);
        signalBadge=text("",12,true);signalBadge.setGravity(Gravity.CENTER_VERTICAL);signalBadge.setPadding(dp(12),0,dp(12),0);signalBadge.setSingleLine(true);
        signalBadge.setOnClickListener(v->{if(!preferences.getBoolean("networkConsent",false))consent(this::renderSignaling);else if(signalState==1)toast("已连接 "+serverKey());else{stopSignaling();ensureSignaling();}});
        connectionInfo.addView(signalBadge,ui.size(-2,48));ui.gap(connectionInfo,8);
        identitySummary=ui.detail("");identitySummary.setTextIsSelectable(true);connectionInfo.addView(identitySummary);renderSignaling();
        ui.gap(content,20);LinearLayout accountSection=settingsGroup(content,"账号与安全");
        settingsLink(accountSection,"账号服务地址",account==null?"":account.baseUrl(),"修改",this::editAccountBase);
        settingsDivider(accountSection);settingsLink(accountSection,"本机配对信息","核对设备指纹与配对身份","查看",this::showPairingInfo);
        ui.gap(content,20);LinearLayout privacy=settingsGroup(content,"隐私与存储");
        settingsLink(privacy,"隐私与授权","",preferences.getBoolean("networkConsent",false)?"已授权":"未授权",this::privacyPage);settingsDivider(privacy);
        previewSwitch=new Switch(this);settingsControl(privacy,"保存远程画面预览","仅保存在此手机，可随时清除。",previewSwitch);
        previewSwitch.setOnCheckedChangeListener((button,checked)->{if(updatingPreviewSwitch)return;if(checked){renderPreviews();confirmPreviewSaving();}else previews.setEnabled(false);});
        settingsDivider(privacy);clearPreviewsButton=ui.action(L10n.tr("清除预览图"),RED,this::confirmClearPreviews);clearPreviewsButton.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);clearPreviewsButton.setTypeface(Typeface.DEFAULT);clearPreviewsButton.setPadding(dp(16),0,dp(16),0);privacy.addView(clearPreviewsButton,ui.size(-1,48));
        previewCleanupError=text("",12,false);previewCleanupError.setTextColor(RED);previewCleanupError.setPadding(dp(16),dp(8),dp(16),dp(12));privacy.addView(previewCleanupError);renderPreviews();
        ui.gap(content,20);LinearLayout about=section(content,"",MobileUi.SETTINGS_CARD_RADIUS);LinearLayout aboutLink=link(about,L10n.tr("关于"),L10n.tr("新版本"),this::about);aboutUpdateRow=aboutLink;
        aboutUpdateLabel=(TextView)aboutLink.getChildAt(1);aboutUpdateLabel.setPadding(0,0,dp(8),0);
        aboutUpdateDot=updateDot();LinearLayout.LayoutParams dotPosition=new LinearLayout.LayoutParams(dp(8),dp(8));dotPosition.setMarginEnd(dp(8));aboutLink.addView(aboutUpdateDot,2,dotPosition);renderAppUpdates();
    }
    private void editAccountBase(){
        if(account==null)return;
        LinearLayout fields=column();fields.setPadding(dp(20),dp(8),dp(20),0);
        EditText input=field(L10n.tr("账号服务地址"),InputType.TYPE_TEXT_VARIATION_URI);
        input.setText(account.baseUrl());input.setSelectAllOnFocus(true);
        fields.addView(input,ui.size(-1,MobileUi.FIELD));
        new AlertDialog.Builder(this).setTitle(L10n.tr("账号服务地址"))
            .setView(fields).setNegativeButton(L10n.tr("取消"),null)
            .setPositiveButton(L10n.tr("保存"),(dialog,which)->{
                String value=input.getText().toString().trim();
                if(!value.startsWith("https://")){toast(L10n.tr("账号服务地址需要以 https:// 开头"));return;}
                account.baseUrl(value);accountChanged();settings();
            }).show();
    }
    private void sessionProfiles(){
        LinearLayout content=formPage("session-profiles",L10n.tr("会话设置"),this::settings);
        showProfileSelector(content,null);
        ui.gap(content,20);
    }
    private void hardwareKeySwitch(LinearLayout card, String label, String preference, java.util.function.Consumer<Boolean> update) {
        LinearLayout item = row();
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setPadding(dp(16), dp(10), dp(16), dp(10));
        item.addView(text(label, 16, false), new LinearLayout.LayoutParams(0, -2, 1));
        Switch toggle = new Switch(this);
        toggle.setContentDescription(label);
        toggle.setChecked(preferences.getBoolean(preference, false));
        toggle.setOnCheckedChangeListener((button, checked) -> {
            preferences.edit().putBoolean(preference, checked).apply();
            update.accept(checked);
        });
        item.addView(toggle);
        card.addView(item);
    }
    private void showPairingInfo(){
        NativeSession.pairingInfo(this,localIdentity,info->{
            if(isFinishing()||isDestroyed()||!page.equals("settings"))return;
            if(info==null){toast(L10n.tr("安全存储不可用，请解锁设备后重试"));return;}
            TextView fingerprint=text(info.optString("fingerprint").replaceAll("(.{4})(?!$)","$1 "),14,false);
            fingerprint.setTypeface(android.graphics.Typeface.MONOSPACE);fingerprint.setTextIsSelectable(true);fingerprint.setPadding(dp(24),dp(16),dp(24),dp(16));
            new AlertDialog.Builder(this).setTitle(L10n.tr("本机配对信息"))
                .setMessage(L10n.tr("将配对信息添加到被控端的可信设备列表，并核对指纹。"))
                .setView(fingerprint).setNegativeButton(L10n.tr("取消"),null)
                .setPositiveButton(L10n.tr("复制配对信息"),(dialog,which)->{
                    try{((ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("CrossDesk",info.getString("pairing")));toast(L10n.tr("配对信息已复制。"));}
                    catch(Exception error){toast(L10n.tr("无法复制配对信息，请重试。"));}
                }).show();
        });
    }
    private void confirmPreviewSaving(){
        previewDialog=new AlertDialog.Builder(this).setTitle(L10n.tr("保存远程画面预览？"))
            .setMessage(L10n.tr("预览可能包含远程电脑上的个人或工作信息。开启后，每次连接会自动将一张画面保存在本机并显示在最近连接中。你可以随时关闭并清除。"))
            .setNegativeButton(L10n.tr("取消"),null).setPositiveButton(L10n.tr("开启保存"),(d,w)->previews.setEnabled(true)).show();
        previewDialog.setOnDismissListener(d->{previewDialog=null;renderPreviews();});
    }
    private void confirmClearPreviews(){
        previewDialog=new AlertDialog.Builder(this).setTitle(L10n.tr("清除预览图？"))
            .setMessage(L10n.tr("将删除本机保存的所有远程预览图，保留连接记录和密码。")+(previews.enabled()?L10n.tr("后续连接仍会保存新的预览图。"):""))
            .setNegativeButton(L10n.tr("取消"),null).setPositiveButton(L10n.tr("清除"),(d,w)->previews.clear()).show();
        previewDialog.setOnDismissListener(d->previewDialog=null);
    }
    private void renderPreviews(){
        if(previews==null)return;
        if(!previews.enabled()||previews.cleaning)previewCapture=null;
        if(previewSwitch!=null){updatingPreviewSwitch=true;previewSwitch.setChecked(previews.enabled());previewSwitch.setEnabled(preferences.getBoolean("networkConsent",false)&&!previews.cleaning);updatingPreviewSwitch=false;}
        if(clearPreviewsButton!=null){clearPreviewsButton.setText(previews.cleaning?L10n.tr("正在清除…"):L10n.tr("清除预览图"));clearPreviewsButton.setEnabled(!previews.cleaning);}
        if(previewCleanupError!=null){previewCleanupError.setText(previews.cleanupError);previewCleanupError.setVisibility(previews.cleanupError.isEmpty()?View.GONE:View.VISIBLE);}
        for(Runnable card:previewCards)card.run();
    }
    private void capturePreviewIfNeeded(){
        if(!ready||video==null||previewCapture==null||previewCopying||!previews.current(previewCapture))return;
        if(!history.contains(serverKey(),connectedRemote)){previewCapture=null;return;}
        RemotePreviewStore.Capture capture=previewCapture;NativeSession source=session;previewCopying=true;
        video.capturePreview(bitmap->{
            if(session!=source||previewCapture!=capture||!previews.current(capture)){if(bitmap!=null)bitmap.recycle();return;}
            previewCopying=false;
            if(bitmap!=null){previewCapture=null;previews.save(capture,bitmap);}
            else if(++previewAttempts>=3)previewCapture=null;
        });
    }
    private SegmentedControl segments(String[] titles,int selected,boolean enabled,java.util.function.IntConsumer changed){
        return new SegmentedControl(ui,titles,selected,enabled,changed);
    }
    private boolean saveServer(EditText address,EditText number){
        String name=address.getText().toString().trim();int value;try{value=Integer.parseInt(number.getText().toString());}catch(NumberFormatException e){number.setError(L10n.tr("请输入 1–65535 范围内的端口"));return false;}
        if(name.length()>255||!name.matches("[A-Za-z0-9.-]+(?:/[A-Za-z0-9._~-]*)?")||name.startsWith(".")||name.endsWith(".")||name.endsWith("/")){address.setError(L10n.tr("填写主机名或 IPv4 地址，可带一段路径，不含协议"));return false;}if(value<1||value>65535){number.setError(L10n.tr("端口范围为 1–65535"));return false;}host=name;port=value;preferences.edit().putString("host",host).putInt("port",port).apply();ensureSignaling();return true;
    }
    private void announcements(){
        installRoot("announcements",false);LinearLayout bar=navigation(L10n.tr("通知公告"),()->home(""));
        bar.removeViewAt(bar.getChildCount()-1);announcementRefresh=ui.iconButton("refresh",L10n.tr("刷新公告"),announcementInbox::refresh);bar.addView(announcementRefresh,ui.size(44,44));
        announcementView=new AnnouncementView(ui,announcementInbox,null,this::announcementDetail,this::connectAnnouncements);
        root.addView(announcementView,new LinearLayout.LayoutParams(-1,0,1));announcementInbox.refresh();renderAnnouncements();
    }
    private void announcementDetail(AnnouncementInbox.Item item){
        installRoot("announcement-detail",false);navigation(L10n.tr("公告详情"),this::announcements);
        announcementView=new AnnouncementView(ui,announcementInbox,item,this::announcementDetail,this::connectAnnouncements);
        root.addView(announcementView,new LinearLayout.LayoutParams(-1,0,1));announcementInbox.markRead(item);
    }
    private void connectAnnouncements(){
        if(!preferences.getBoolean("networkConsent",false))consent(()->{ensureSignaling();renderAnnouncements();});
        else{stopSignaling();ensureSignaling();}
    }
    private void renderAnnouncements(){
        if(announcementBadge!=null){int unread=announcementInbox.unread;announcementBadge.setText(unread>99?"99+":String.valueOf(unread));announcementBadge.setVisibility(unread>0?View.VISIBLE:View.GONE);
            if(android.os.Build.VERSION.SDK_INT>=30)((View)announcementBadge.getParent()).setStateDescription(unread>0?L10n.format("{0} 条未读",unread):L10n.tr("无未读公告"));}
        if(announcementRefresh!=null){boolean enabled=announcementInbox.isConnected()&&!announcementInbox.loading;announcementRefresh.setEnabled(enabled);announcementRefresh.setAlpha(enabled?1:.4f);}
        if(announcementView!=null)announcementView.render();
    }
    @Override public void announcement(JSONObject message){
        if(!preferences.getBoolean("networkConsent",false)||signalState!=1)return;
        if("announcements_changed".equals(message.optString("type")))announcementInbox.catalogChanged(message.optBoolean("reset_pages"));else announcementInbox.receive(message);
    }
    @Override public void announcementFailed(String requestId){announcementInbox.failed(requestId);}
    private void privacyPage(){
        LinearLayout content=formPage("privacy",L10n.tr("隐私与授权"),this::settings);LinearLayout card=section(content,"");boolean consent=preferences.getBoolean("networkConsent",false);link(card,L10n.tr("授权状态"),consent?L10n.tr("已授权"):L10n.tr("未授权"),()->{});ui.divider(card);link(card,L10n.tr("隐私政策"),"",this::privacyPolicyPage);
        footer(content,L10n.tr("设备身份及选择保存的访问密码使用 Android Keystore 加密。连接记录仅保存在本机，不纳入设备备份。剪贴板内容在结束会话时清除。离开应用后通过画中画或连接通知保持会话，可在应用或通知中断开。"));
        if(consent)content.addView(ui.action(L10n.tr("撤回联网授权"),RED,()->new AlertDialog.Builder(this).setTitle(L10n.tr("撤回联网授权？")).setMessage(L10n.tr("撤回后将停止远程连接、关闭画面预览保存并清除已有预览。连接记录和密码会保留，重新连接前需再次授权。")).setNegativeButton(L10n.tr("取消"),null).setPositiveButton(L10n.tr("撤回"),(d,w)->{preferences.edit().putBoolean("networkConsent",false).apply();appUpdates.setEnabled(false);previews.setEnabled(false);stopSignaling();announcementInbox.reset();privacyPage();}).show()));else content.addView(ui.primary(L10n.tr("阅读并授权"),()->consent(this::privacyPage)));
    }
    private void privacyPolicyPage(){
        installRoot("privacy-policy",false);navigation(L10n.tr("隐私政策"),this::privacyPage);
        root.addView(new PrivacyPolicyDocument(this).view(ui),new LinearLayout.LayoutParams(-1,0,1));
    }
    String applicationVersion(){
        try{return getPackageManager().getPackageInfo(getPackageName(),0).versionName;}catch(android.content.pm.PackageManager.NameNotFoundException error){return "";}
    }
    View updateDot(){View dot=new View(this);dot.setBackground(ui.background(RED,4));dot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);return dot;}
    boolean hasNetworkConsent(){return preferences.getBoolean("networkConsent",false);}
    void checkAppUpdates(){
        if(hasNetworkConsent())appUpdates.checkNow();
        else consent(appUpdates::checkNow);
    }
    private void renderAppUpdates(){
        boolean available=appUpdates.updateAvailable();
        if(settingsUpdateDot!=null)settingsUpdateDot.setVisibility(available?View.VISIBLE:View.GONE);
        if(aboutUpdateDot!=null)aboutUpdateDot.setVisibility(available?View.VISIBLE:View.GONE);
        if(aboutUpdateLabel!=null)aboutUpdateLabel.setVisibility(available?View.VISIBLE:View.GONE);
        if(settingsUpdateButton!=null)settingsUpdateButton.setContentDescription(available?L10n.tr("设置，有新版本"):L10n.tr("设置"));
        if(aboutUpdateRow!=null)aboutUpdateRow.setContentDescription(available?L10n.tr("关于，有新版本"):L10n.tr("关于"));
        if(aboutPages!=null&&page.equals("about"))aboutPages.renderUpdates();
    }
    private void about(){
        if(aboutPages==null)aboutPages=new AboutPages(this,ui,this::settings,appUpdates);aboutPages.show();
    }
    private void sendText(String value){sendTextEdit(0,value);}
    private boolean sendTextEdit(int count,String value){
        if(session==null)return false;
        if(session.textEdit(count,value))return true;
        toast(L10n.tr("当前远端不支持直接输入此文本，请使用支持文本输入的被控端版本，或通过剪贴板发送"));return false;
    }
    private void sendKeyChord(int code, int... modifiers) {
        if (!ready || session == null) return;
        // Capture ownership on the input thread before queuing the chord on RTC.
        int[] addedModifiers = Arrays.stream(RemoteShortcuts.normalize(modifiers))
                .filter(modifier -> !physicalKeyboard.isHeld(modifier)).toArray();
        session.chord(code, addedModifiers, !physicalKeyboard.isHeld(code));
    }
    private void shortcut(int code){sendKeyChord(code, hostPlatform.equals("macos") ? 0x5B : 0x11);}
    private void restoreSelectedDisplay(){
        if(displayRestored||!ready||session==null||displays.length()==0)return;
        displayRestored=true;selectedDisplay=Math.max(0,Math.min(Math.min(8,displays.length())-1,selectedDisplay));
        if(video!=null)video.setTouchDisplay(selectedDisplay);
        if(selectedDisplay>0)session.control(4,selectedDisplay);
        if(controls!=null)controls.displayResolutions(displayResolutions,selectedDisplay);
    }
    private void selectDisplay(){
        if(!ready)return;int count=Math.min(displays.length(),8);if(count==0){toast(L10n.tr("等待远端屏幕信息"));return;}String[] labels=new String[count];for(int i=0;i<count;i++){JSONObject display=displays.optJSONObject(i);labels[i]=(i+1)+" · "+(display==null?L10n.tr("显示器"):display.optString("name",L10n.tr("显示器")));}new AlertDialog.Builder(this).setTitle(L10n.tr("显示器")).setItems(labels,(d,w)->{if(session!=null){if(w!=selectedDisplay&&video!=null)video.resetViewport();selectedDisplay=w;if(video!=null)video.setTouchDisplay(w);preferences.edit().putInt("selectedDisplay",w).apply();session.control(4,w);if(controls!=null)controls.displayResolutions(displayResolutions,selectedDisplay);if(controls!=null)controls.resetVideoStatistics();}}).show();
    }
    private void secureAttention(){
        if(!ready||session==null||!hostPlatform.equals("windows"))return;
        if(!remoteServiceAvailable){controlFeedback(L10n.tr("请在远端启用 CrossDesk 系统服务后重试"));return;}
        session.secureAttention();
    }
    private void chooseFile(){
        if(!ready||session==null)return;
        openDocument(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),PICK_FILE);
    }
    private void saveReceivedFile(){
        if(!ready||session==null||receivedFile==null)return;
        documentToSave=receivedFile;
        openDocument(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE,receivedFile.getName()),SAVE_FILE);
    }
    private void openDocument(Intent intent,int request){
        if(documentSession!=null)return;
        documentSession=session;releaseKeys();
        pictureInPicture.choosingDocument(true);updatePictureInPicture();
        try{startActivityForResult(intent,request);mainHandler.postDelayed(documentTimeout,5*60*1000);}
        catch(android.content.ActivityNotFoundException error){documentSession=null;documentToSave=null;pictureInPicture.choosingDocument(false);updatePictureInPicture();controlFeedback(L10n.tr("此设备没有可用的文件选择器"));}
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request!=PICK_FILE&&request!=PICK_MEDIA&&request!=SAVE_FILE)return;
        NativeSession source=documentSession;java.io.File saved=documentToSave;
        documentSession=null;documentToSave=null;mainHandler.removeCallbacks(documentTimeout);
        pictureInPicture.choosingDocument(false);updatePictureInPicture();
        if(source==null||source!=session||!ready||result!=RESULT_OK||data==null||data.getData()==null)return;
        if(request==PICK_FILE||request==PICK_MEDIA)source.sendFile(data.getData());else if(saved!=null)source.saveFile(saved,data.getData());
    }
    @Override public void fileTransfer(String name,double progress,boolean sending,java.io.File received){
        if(!ready)return;
        if(received!=null)receivedFile=received;
        String fileStatus=progress<0?L10n.format("{0} 传输失败",name):(sending?L10n.tr("发送 "):L10n.tr("接收 "))+name+(progress>=1?L10n.tr(" · 已完成"):" · "+(int)(progress*100)+"%");
        if(controls!=null)controls.fileStatus(fileStatus,receivedFile!=null);
        if(detailDevice!=null&&connectedRemote.equals(detailDevice.id)){
            int found=-1;for(int i=0;i<transferRecords.size();i++){TransferRecord row=transferRecords.get(i);if(row.name.equals(name)&&row.sending==sending){found=i;break;}}
            if(found>=0)transferRecords.set(found,new TransferRecord(name,progress,sending,received!=null?received:transferRecords.get(found).file));
            else transferRecords.add(0,new TransferRecord(name,progress,sending,received));
            if(page.equals("transfer")&&transferContent!=null)renderTransferPage(detailDevice);
        }
        if(progress<0||progress>=1)toast(fileStatus);
    }
    @Override public void quickApps(JSONObject message){
        if(!foreground){if(backgroundSession!=null)backgroundSession.deferQuickApps(message);return;}
        long id=message.optLong("id",-1);String operation=pendingQuickAppOps.remove(id);
        AccountApi.Device catalogDevice=pendingQuickCatalogDevices.remove(id);
        if(operation==null)return;
        if(!message.optBoolean("ok",false)){
            String error=message.optString("error",L10n.tr("请重试"));
            toast(operation.equals("list")?L10n.tr("无法获取应用目录：")+error:L10n.tr("快速启动失败：")+error);return;
        }
        JSONObject result=message.optJSONObject("result");if(result==null){toast(L10n.tr("远端返回了无效的快速启动结果"));return;}
        if(operation.equals("list")){
            JSONArray apps=result.optJSONArray("apps");if(apps==null){toast(L10n.tr("远端没有返回应用目录"));return;}
            AccountApi.Device target=catalogDevice!=null?catalogDevice:detailDevice;
            if(target!=null)chooseQuickApps(target,apps);return;
        }
        if(result.optBoolean("accepted",false))toast(L10n.tr("已请求远端启动应用"));
        else toast(L10n.tr("远端未接受快速启动请求"));
    }
    @Override public void controlFeedback(String message){
        toast(message);
    }
    private void clipboard() {
        NativeSession target = session;
        if (!ready || target == null) return;
        EditText input = field(L10n.tr("要发送到远端的文本"),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setSingleLine(false);
        input.setMinLines(3);
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        try {
            ClipData clip = clipboard.getPrimaryClip();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    CharSequence text = clip.getItemAt(i).getText();
                    if (!TextUtils.isEmpty(text)) {
                        input.setText(text.toString());
                        break;
                    }
                }
            }
        } catch (SecurityException denied) {
            input.setError(L10n.tr("无法访问剪贴板，请重试。"));
        }
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(L10n.tr("剪贴板")).setView(input)
                .setMessage(L10n.tr("发送后，在远程键盘中点击“粘贴”。接收的远端文本可手动复制到本机。"))
                .setNegativeButton(L10n.tr("关闭"), null)
                .setNeutralButton(L10n.tr("复制远端文本"), (d, w) -> {
                    if (!remoteClipboard.isEmpty()) {
                        clipboard.setPrimaryClip(ClipData.newPlainText("CrossDesk", remoteClipboard));
                    }
                })
                .setPositiveButton(L10n.tr("发送文本"), null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String text = input.getText().toString();
            if (text.isEmpty()) {
                input.setError(L10n.tr("剪贴板中没有文本"));
                return;
            }
            byte[] bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            if (bytes.length > NativeSession.MAX_CLIPBOARD_BYTES) {
                input.setError(L10n.tr("文本超过 128 KB"));
                return;
            }
            if (text.indexOf('\0') >= 0 || !ready || session != target || target.isClosed()) {
                input.setError(L10n.tr("指令发送失败，请重试"));
                return;
            }
            target.sendClipboard(bytes);
            dialog.dismiss();
        });
    }
    void licenseDocument(String title,String value,Runnable back){
        installRoot("document:"+title,false);navigation(title,back);
        // Bound each selectable accessibility node while keeping every character of long notices.
        java.util.List<String> chunks=new java.util.ArrayList<>();
        for(int start=0;start<value.length();){int end=Math.min(start+4000,value.length());if(end<value.length()){int newline=value.lastIndexOf('\n',end-1);if(newline>start)end=newline+1;else if(Character.isHighSurrogate(value.charAt(end-1)))end--;}chunks.add(value.substring(start,end));start=end;}
        ListView paragraphs=new ListView(this);paragraphs.setBackgroundColor(CARD);paragraphs.setDivider(null);paragraphs.setClipToPadding(false);paragraphs.setPadding(0,dp(8),0,dp(8));
        paragraphs.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,chunks){
            @Override public View getView(int position,View reuse,ViewGroup parent){
                TextView item=(TextView)super.getView(position,reuse,parent);item.setTextColor(INK);item.setTextSize(16);item.setAutoLinkMask(android.text.util.Linkify.WEB_URLS);item.setText(getItem(position));item.setTextIsSelectable(true);item.setLinksClickable(true);item.setLinkTextColor(BLUE);item.setPadding(dp(16),dp(8),dp(16),dp(8));return item;
            }
        });root.addView(paragraphs,new LinearLayout.LayoutParams(-1,0,1));
    }
    private void ensureSignaling(){
        if(!foreground||!preferences.getBoolean("networkConsent",false))return;
        if(signaling!=null&&!signaling.isClosed()&&signalingServer.equals(serverKey())){
            if(signalState==1){recentPresence.setConnected(true,android.os.SystemClock.elapsedRealtime());mainHandler.removeCallbacks(presenceTick);mainHandler.post(presenceTick);announcementInbox.setConnected(true);}
            renderSignaling();return;
        }
        if(!announcementServer.equals(serverKey())){announcementInbox.reset();announcementServer=serverKey();}
        stopSignaling();signalState=0;signalError="";signalingServer=serverKey();
        signaling=new NativeSession(this,host,port,"","",this);
        renderSignaling();signaling.start();
    }
    private void stopSignaling(){
        mainHandler.removeCallbacks(presenceTick);recentPresence.setConnected(false,android.os.SystemClock.elapsedRealtime());
        announcementInbox.setConnected(false);
        if(signaling!=null)signaling.close();
        signaling=null;signalingServer="";localIdentity="";signalState=-1;signalError="";renderSignaling();
    }
    private void renderSignaling(){
        boolean consent=preferences.getBoolean("networkConsent",false);
        boolean connected=consent&&signalError.isEmpty()&&signalState==1;
        String label;int tint,background;
        if(!consent){label=L10n.tr("等待隐私授权");tint=AMBER;background=WARN_WASH;}
        else if(!signalError.isEmpty()){label=signalError.contains("TLS")?L10n.tr("证书校验失败 · 点击重试"):L10n.tr("连接失败 · 点击重试");tint=RED;background=DANGER_WASH;}
        else if(connected){label=L10n.tr("已连接服务器");tint=GREEN;background=SUCCESS_WASH;}
        else{label=signalState==0?L10n.tr("正在连接服务器…"):signalState==4?L10n.tr("正在重连服务器…"):L10n.tr("未连接服务器 · 点击重试");tint=AMBER;background=WARN_WASH;}
        if(signalBadge!=null){
            android.graphics.drawable.Drawable icon=connected?getDrawable(R.drawable.ic_check_circle):null;
            if(icon!=null){int size=dp(14);icon.setBounds(0,0,size,size);}
            signalBadge.setCompoundDrawablesRelative(icon,null,null,null);signalBadge.setCompoundDrawablePadding(dp(6));
            signalBadge.setText(label);signalBadge.setTextColor(tint);signalBadge.setBackground(ui.background(background,20));signalBadge.setContentDescription(signalError.isEmpty()?label:signalError+L10n.tr("，点击重试"));
        }
        if(identitySummary!=null)identitySummary.setText(!consent?L10n.tr("完成隐私授权后登记本机身份"):!localIdentity.isEmpty()?L10n.format("本机 ID  {0}",localIdentity):!signalError.isEmpty()?signalError:L10n.tr("正在获取本机 ID…"));
    }
    @Override public void signaling(int state,String deviceId){
        if(state==1&&!announcedSelf&&!deviceId.isEmpty()&&account!=null){
            announcedSelf=true;
            account.announce(deviceId.trim(),android.os.Build.MODEL);
        }
        signalState=state;localIdentity=deviceId;signalError="";renderSignaling();
        if(state==1&&session!=null&&!ready)session.connectAs(deviceId);
        long now=android.os.SystemClock.elapsedRealtime();recentPresence.watch(history.list(serverKey()),now);
        recentPresence.setConnected(foreground&&preferences.getBoolean("networkConsent",false)&&state==1&&!deviceId.isEmpty(),now);
        mainHandler.removeCallbacks(presenceTick);if(recentPresence.isConnected())mainHandler.postDelayed(presenceTick,1000);
        if(preferences.getBoolean("networkConsent",false)){announcementInbox.configure(host,port,deviceId);announcementInbox.setConnected(state==1);}
    }
    @Override public void presence(JSONObject message){recentPresence.receive(message,android.os.SystemClock.elapsedRealtime());}
    @Override public void status(String value){if(session!=null&&status!=null)status.setText(value);}
    @Override public void connected(){
        // Transport readiness can be reported again after ICE changes its selected path.
        // The first success consumes pendingPassword; a duplicate must not save it again.
        if(session==null||ready)return;ready=true;if(progressDialog!=null){progressDialog.dismiss();progressDialog=null;}
        try{history.save(serverKey(),connectedRemote,connectedRemote,hostPlatform,rememberPassword,pendingPassword,session.verifiedKey);}catch(Exception error){toast(L10n.tr("密码保存失败，本次连接仍可使用"));}pendingPassword="";
        if(session.toolOnly){terminalScreen();prepareBackgroundSession(true);return;}
        if(!pendingDeviceAction.isEmpty()){
            String action=pendingDeviceAction;pendingDeviceAction="";
            if(action.equals("file"))chooseFile();
            else if(action.startsWith("transfer-")){String kind=action.substring("transfer-".length());incomingTransferRequested=action.equals("transfer-receive");if(!incomingTransferRequested)pendingTransferPickerKind=kind;}
            else if(action.equals("restart")||action.equals("shutdown"))requestSystemAction(action.equals("restart")?"reboot":"shutdown",true);
            else if(action.equals("watch")&&session!=null)session.viewOnly(true);
        }
        try{sessionScreen(preferences.getBoolean("autoLandscape",false));}
        catch(Throwable error){CrossDeskApplication.log(error);toast(L10n.tr("连接失败：")+error);end("");return;}
        if(!canUsePictureInPicture())prepareBackgroundSession(true);
        restoreSelectedDisplay();restoreSessionExtensions();syncLocalClipboard();
        if(videoSettings.supported&&videoSettings.requestId==0)updateVideoSettings(videoSettings.selection);
        if(incomingTransferRequested){incomingTransferRequested=false;showTransferPage(detailDevice);}
        if(!pendingTransferPickerKind.isEmpty()){
            String kind=pendingTransferPickerKind;pendingTransferPickerKind="";
            mainHandler.post(()->{if(ready&&session!=null)openTransferPicker(kind);});
        }
        if(foreground&&preferences.getBoolean("networkConsent",false))remoteVersionCheck.connected();
    }
    @Override public void ended(String reason){
        if(session!=null)end(reason);
    }
    @Override public void signalingEnded(String reason){
        stopSignaling();signalError=reason;renderSignaling();
        if(session!=null&&!ready&&!connectedRemote.contains(":"))end(reason);
    }
    @Override public void hostKeyChanged(String oldKey,String newKey){
        String id=connectedRemote;
        end("");
        if(!foreground || !newKey.matches("[0-9a-f]{64}"))return;
        String keys=oldKey+"\n↓\n"+newKey;
        new AlertDialog.Builder(this).setMessage(L10n.tr("设备身份已变化。核对以下公钥指纹后，重新输入密码。")+"\n"+keys)
            .setNegativeButton(L10n.tr("取消"),null)
            .setNeutralButton(L10n.tr("复制指纹"),(d,w)->getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("CrossDesk",keys)))
            .setPositiveButton(L10n.tr("连接新设备"),(d,w)->{expectedHostKey=newKey;passwordSheet(id,"",true);}).show();
    }
    @Override public void passwordRejected(){
        if(session==null)return;
        String id=connectedRemote;boolean remember=rememberPassword;
        end("");
        // Let the user replace an expired credential; never retry it automatically.
        if(foreground)passwordSheet(id,L10n.tr("访问密码错误，请重新输入"),remember);
    }
    private void cancelVideoSettingsTimeout(){if(videoSettingsTimeout!=null)mainHandler.removeCallbacks(videoSettingsTimeout);videoSettingsTimeout=null;}
    private void showRemoteUpdate(){
        if(!ready||session==null||!foreground||pictureInPictureUi||isInPictureInPictureMode()||isFinishing()||!preferences.getBoolean("networkConsent",false))return;
        remoteUpdateDialog=new AlertDialog.Builder(this).setTitle(L10n.tr("升级提示")).setMessage(L10n.tr(RemoteVersionCheck.NOTICE)).setPositiveButton(L10n.tr("知道了"),null).create();
        remoteUpdateDialog.setOnDismissListener(dialog->remoteUpdateDialog=null);
        remoteUpdateDialog.setCanceledOnTouchOutside(false);
        remoteUpdateDialog.show();
    }
    private void resetRemoteVersionCheck(){
        remoteVersionCheck.reset();
        if(remoteUpdateDialog!=null){remoteUpdateDialog.dismiss();remoteUpdateDialog=null;}
    }
    private void cancelDisplayResolutionTimeout(){if(displayResolutionTimeout!=null)mainHandler.removeCallbacks(displayResolutionTimeout);displayResolutionTimeout=null;}
    private void updateDisplayResolution(RemoteDisplayResolutions.Mode mode){
        if(!ready||session==null||!hasNetworkConsent())return;
        RemoteDisplayResolutions.Display display=displayResolutions.display(selectedDisplay);
        if(!displayResolutions.pending&&display!=null&&display.supports(mode)&&display.current.same(mode)){
            session.rememberDisplayResolution(display);return;
        }
        RemoteDisplayResolutions.Request request=displayResolutions.begin(selectedDisplay,mode);if(request==null)return;
        cancelDisplayResolutionTimeout();session.displayResolution(request);
        if(controls!=null)controls.displayResolutions(displayResolutions,selectedDisplay);
        displayResolutionTimeout=()->{displayResolutions.expire(request.id);if(controls!=null)controls.displayResolutions(displayResolutions,selectedDisplay);};
        mainHandler.postDelayed(displayResolutionTimeout,10000);
    }
    @Override public void displayResolutionFailed(long requestId){
        displayResolutions.expire(requestId);
        if(!displayResolutions.pending)cancelDisplayResolutionTimeout();
        if(controls!=null)controls.displayResolutions(displayResolutions,selectedDisplay);
    }
    private RemoteVideoSettings loadVideoDefaults(SharedPreferences defaults) {
        android.util.DisplayMetrics metrics = getResources().getDisplayMetrics();
        return new RemoteVideoSettings(defaults, Math.max(metrics.widthPixels, metrics.heightPixels));
    }
    private void resetVideoSettings(){
        cancelDisplayResolutionTimeout();displayResolutions=new RemoteDisplayResolutions();
        cancelVideoSettingsTimeout();
        android.util.DisplayMetrics metrics=getResources().getDisplayMetrics();
        videoSettings=new RemoteVideoSettings(preferences.getInt("videoPreference",1),Math.max(metrics.widthPixels,metrics.heightPixels),
                preferences.getInt("defaultVideoQuality",-1),preferences.getInt("defaultCaptureFrameRate",30));
    }
    private void updateVideoSettings(RemoteVideoSettings.Values value){updateVideoSettings(value,RemoteVideoSettings.SAVE_QUALITY|RemoteVideoSettings.SAVE_FRAME_RATE|RemoteVideoSettings.SAVE_PREFERENCE);}
    private void updateVideoSettings(RemoteVideoSettings.Values value,int saveFields){
        if(!ready||session==null||!hasNetworkConsent())return;
        if(streamSettings.active||streamSettings.pending){updateStreamSettings(streamSettings.pending?streamSettings.bitrate:streamSettings.appliedBitrate,value);return;}
        long request=videoSettings.begin(value,saveFields);if(request<0)return;
        cancelVideoSettingsTimeout();if(controls!=null)controls.videoSettings(videoSettings);session.videoSettings(value,request);
        videoSettingsTimeout=()->{videoSettings.expire(request);if(controls!=null)controls.videoSettings(videoSettings);};mainHandler.postDelayed(videoSettingsTimeout,5000);
    }
    private void restoreSessionExtensions(){
        if(!ready||session==null)return;
        if(controls!=null)controls.extensionCapabilities(systemOperations,streamSettings.supported,streamSettings.appliedBitrate);
        if(!systemStateRequested&&session.supportsSystemAction("status")){
            systemStateRequested=true;requestSystemAction("status",false);
            if(sessionPreferences.getBoolean("speakerMutePreference",false)&&session.supportsSystemAction("speaker_mute"))requestSystemAction("speaker_mute",true);
        }
        if(streamSettings.supported&&!streamSettings.active&&!streamSettings.pending&&sessionPreferences.getInt("customBitrate",0)>0)updateStreamSettings(sessionPreferences.getInt("customBitrate",0),videoSettings.selection);
    }
    private long nextExtensionRequest(){extensionRequest=(extensionRequest+1)&0xffffffffL;if(extensionRequest==0)extensionRequest=100000;return extensionRequest;}
    private void updateStreamSettings(int megabits,RemoteVideoSettings.Values values){
        if(!ready||session==null||!streamSettings.valid(megabits)||!session.supportsStreamBitrate()){toast("被控端不支持自定义码率");return;}
        cancelVideoSettingsTimeout();if(videoSettings.pending)videoSettings.expire(videoSettings.requestId);
        long request=session.nextStreamRequestId();streamSettings.begin(request,megabits,values,!muted);
        if(!session.streamSettings(60,values.quality,values.frameRate,values.preference,!muted,0,0,megabits*1000000,request)){streamSettings.expire(request);toast("码率设置暂不可用");return;}
        if(streamTimeout!=null)mainHandler.removeCallbacks(streamTimeout);
        streamTimeout=()->{if(streamSettings.pending&&streamSettings.request==request){streamSettings.expire(request);if(session!=null)session.streamSettingsExpired(request);toast("码率调整超时，已保留上次设置");}};mainHandler.postDelayed(streamTimeout,5000);
    }
    private void requestSystemAction(String operation,boolean enabled){
        if(!ready||session==null||session.viewOnly()&&!operation.equals("status")||!session.supportsSystemAction(operation)){toast("当前被控端不支持此操作");return;}
        NativeSession target=session;
        Runnable send=()->{if(!ready||session!=target||target.isClosed()||target.viewOnly()&&!operation.equals("status"))return;long request=nextExtensionRequest();pendingSystemActions.put(request,operation);pendingSystemValues.put(request,enabled);if(!target.systemAction(operation,enabled,true,request)){pendingSystemActions.remove(request);pendingSystemValues.remove(request);toast("此操作暂不可用");return;}mainHandler.postDelayed(()->{if(pendingSystemActions.remove(request)!=null){pendingSystemValues.remove(request);if(!operation.equals("status"))toast("系统操作响应超时");}},5000);};
        if(operation.equals("reboot")||operation.equals("shutdown")||operation.equals("lock"))new AlertDialog.Builder(this).setTitle(operation.equals("reboot")?"重启远端电脑？":operation.equals("shutdown")?"关闭远端电脑？":"锁定远端桌面？").setMessage("此操作将影响远端电脑当前会话，请确认已保存工作。").setNegativeButton("取消",null).setPositiveButton("确认",(d,w)->send.run()).show();else send.run();
    }
    @Override public void data(JSONObject message){
        if(session!=null&&session.toolOnly)return;
        if(session==null)return;
        String extensionType=message.optString("type","");
        if(extensionType.equals("deskhub_preview_status")){
            boolean pending=streamSettings.pending;boolean accepted=streamSettings.receive(message);
            if(accepted){sessionPreferences.edit().putInt("customBitrate",streamSettings.appliedBitrate).apply();RemoteVideoSettings.Values saved=streamSettings.video;videoSettings.selection=videoSettings.applied=saved;preferences.edit().putInt("defaultVideoQuality",saved.quality).putInt("defaultCaptureFrameRate",saved.frameRate).putInt("videoPreference",saved.preference).apply();if(controls!=null){controls.videoSettings(videoSettings);controls.extensionCapabilities(systemOperations,streamSettings.supported,streamSettings.appliedBitrate);}}
            else if(pending&&!streamSettings.pending)toast("被控端未接受码率设置");return;
        }
        if(extensionType.equals("automation_result")){
            long id=message.optLong("id");String operation=pendingSystemActions.remove(id);Boolean enabled=pendingSystemValues.remove(id);
            if(operation!=null){
                JSONObject result=message.optJSONObject("result");boolean ok=message.optBoolean("ok",false)&&result!=null;
                if(operation.equals("status")){if(ok){if(result.has("lock_on_disconnect"))sessionPreferences.edit().putBoolean("lock_on_disconnect",result.optBoolean("lock_on_disconnect")).apply();if(result.has("speaker_muted_by_remote"))sessionPreferences.edit().putBoolean("speaker_mute",result.optBoolean("speaker_muted_by_remote")).apply();if(controls!=null)controls.extensionCapabilities(systemOperations,streamSettings.supported,streamSettings.appliedBitrate);}return;}
                ok=ok&&result.optBoolean("accepted",false);
                if(ok){if(enabled!=null&&(operation.equals("speaker_mute")||operation.equals("lock_on_disconnect"))){sessionPreferences.edit().putBoolean(operation,enabled).apply();if(operation.equals("speaker_mute"))sessionPreferences.edit().putBoolean("speakerMutePreference",enabled).apply();}if(controls!=null)controls.extensionCapabilities(systemOperations,streamSettings.supported,streamSettings.appliedBitrate);toast("操作已被远端接受");}else toast("远端未执行此操作："+message.optString("error","请重试"));
            }return;
        }
        if(session==null)return;
        if(message.optInt("type",-1)==8){if(video!=null)video.cursorState(message,selectedDisplay);return;}
        if(message.optInt("type",-1)==3||message.optInt("type",-1)==16){
            RemoteDisplayResolutions.Display confirmed=displayResolutions.receive(message);
            if(confirmed!=null&&session!=null)session.rememberDisplayResolution(confirmed);
            if(!displayResolutions.pending)cancelDisplayResolutionTimeout();
            if(controls!=null)controls.displayResolutions(displayResolutions,selectedDisplay);
            if(message.optInt("type",-1)==16)return;
        }
        if(message.optInt("type",-1)==5){JSONObject service=message.optJSONObject("service_status");remoteServiceAvailable=service!=null&&service.optBoolean("available",false);return;}
        if(message.optInt("type",-1)==12){
            if(!ready||streamSettings.active||streamSettings.pending)return;long previous=videoSettings.appliedRequestId;videoSettings.receive(message);
            if(videoSettings.appliedRequestId!=previous){RemoteVideoSettings.Values saved=videoSettings.applied;preferences.edit().putInt("defaultVideoQuality",saved.quality).putInt("defaultCaptureFrameRate",saved.frameRate).putInt("videoPreference",saved.preference).apply();}
            if(!videoSettings.pending)cancelVideoSettingsTimeout();if(controls!=null)controls.videoSettings(videoSettings);return;
        }
        if("touch_input_status".equals(message.optString("type"))){
            // View generation fences clear the old gesture; a delayed status UI
            // callback must never cancel a new gesture after recovery completed.
            // Capability and temporary cleanup pause are not the same thing.
            if(controls!=null)controls.setTouchSupported(session!=null&&session.supportsNativeTouch());
            return;
        }
        JSONObject info=message.optJSONObject("host_info");
        if(info!=null){
            hostPlatform=info.optString("platform","");JSONArray list=info.optJSONArray("displays");if(list!=null)displays=list;history.metadata(serverKey(),connectedRemote,info.optString("host_name"),hostPlatform);
            if(controls!=null){controls.setHostPlatform(hostPlatform);controls.setTouchSupported(session!=null&&session.supportsNativeTouch());}
            if(video!=null)video.touchCapabilitiesChanged();
            restoreSelectedDisplay();
            streamSettings.capabilities(info);systemOperations.clear();JSONArray operations=info.optJSONArray("supports_system_operations");if(operations!=null)for(int i=0;i<operations.length();i++)systemOperations.add(operations.optString(i));
            if(controls!=null)controls.extensionCapabilities(systemOperations,streamSettings.supported,streamSettings.appliedBitrate);
            restoreSessionExtensions();
            boolean wasSupported=videoSettings.supported;videoSettings.setSupported(info.optBoolean("supports_video_settings",false),info.optBoolean("supports_high_frame_rate",false));
            if(!videoSettings.supported)cancelVideoSettingsTimeout();
            if(controls!=null)controls.videoSettings(videoSettings);
            if(videoSettings.supported&&!wasSupported)updateVideoSettings(videoSettings.selection, 0);
            if(foreground&&preferences.getBoolean("networkConsent",false))remoteVersionCheck.hostInfo(info);
        }
    }
    private void dismissPrivacyUnlockDialog() {
        if (privacyUnlockDialog != null) { privacyUnlockDialog.dismiss(); privacyUnlockDialog = null; }
    }
    @Override public void privacyChanged() {
        if (controls != null && session != null) controls.privacyScreen(session.privacyScreen);
        if (!ready || session == null || !session.privacyScreen.unlockNotice) {
            dismissPrivacyUnlockDialog(); return;
        }
        if (!foreground || pictureInPictureUi || isInPictureInPictureMode() || isFinishing()) return;
        if (privacyUnlockDialog == null) {
            releaseKeys();
            if (controls != null) { controls.closeKeyboard(); controls.cancelMouseInput(); }
            if (video != null) video.releaseMouse();
            privacyUnlockDialog = new AlertDialog.Builder(this).setTitle(L10n.tr("隐私屏已被解锁"))
                .setMessage(L10n.tr("被控端已通过组合键解除隐私屏。点击“锁定”将重新开启隐私屏，并禁止本机使用组合键解锁。"))
                .setNegativeButton(L10n.tr("确认"), (dialog, which) -> {
                    if (session != null) session.privacyScreen.unlockNotice = false;
                    dismissPrivacyUnlockDialog();
                }).setPositiveButton(L10n.tr("锁定"), null).create();
            privacyUnlockDialog.setCancelable(false);
            privacyUnlockDialog.show();
            privacyUnlockDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                if (session != null) session.lockPrivacy();
            });
        }
        String feedback = session.privacyScreen.feedback(android.os.SystemClock.elapsedRealtime());
        privacyUnlockDialog.setMessage(L10n.tr("被控端已通过组合键解除隐私屏。点击“锁定”将重新开启隐私屏，并禁止本机使用组合键解锁。")
            + (feedback.isEmpty() ? "" : "\n\n" + feedback));
        privacyUnlockDialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(
            !session.isViewOnly() && session.privacyScreen.canLock(android.os.SystemClock.elapsedRealtime()));
    }
    @Override public void videoSize(int width,int height){videoWidth=width;videoHeight=height;if(video!=null)video.videoSize(width,height);if(controls!=null)controls.videoSize(width,height);pictureInPicture.videoSize(width,height);updatePictureInPicture();}
    @Override public void clipboard(String value){
        remoteClipboard=value;
        if(ready&&foreground&&hasWindowFocus()&&sessionPreferences.getBoolean("clipboardSync",false)&&!value.equals(lastSyncedClipboard)){
            lastSyncedClipboard=value;getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("CrossDesk",value));
        }
    }
    @Override public void statistics(RemoteNetworkStatistics.Snapshot value){if(controls!=null)controls.statistics(value);if(value.fps>0)capturePreviewIfNeeded();}
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int keyCode = event.getKeyCode(), deviceId = event.getDeviceId();
        if (event.getAction() == KeyEvent.ACTION_UP) {
            // Release the original route even if the modifier state or focused view changed.
            return physicalKeyboard.up(deviceId, keyCode) || super.dispatchKeyEvent(event);
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN || !foreground || !resumed || !ready || session == null ||
            session.isClosed() || session.isViewOnly() || !page.equals("session") || pictureInPictureUi || isInPictureInPictureMode() ||
            privacyUnlockDialog != null || (controls != null && controls.hasLocalPage()) || !hasWindowFocus() || keyCode == KeyEvent.KEYCODE_BACK) {
            return super.dispatchKeyEvent(event);
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN || !foreground || !resumed || !ready || session == null ||
            session.isClosed() || session.isViewOnly() || !page.equals("session") || pictureInPictureUi || isInPictureInPictureMode() ||
            privacyUnlockDialog != null || !hasWindowFocus() || keyCode == KeyEvent.KEYCODE_BACK) {
            return super.dispatchKeyEvent(event);
        }
        InputDevice device = event.getDevice();
        boolean hardware = device != null && !device.isVirtual() && (event.getFlags() & KeyEvent.FLAG_SOFT_KEYBOARD) == 0
                && event.isFromSource(InputDevice.SOURCE_KEYBOARD);
        View focus = getCurrentFocus();
        boolean remoteEditor = focus instanceof RemoteKeyboardInput;
        boolean shortcut = event.isCtrlPressed() || event.isAltPressed() || event.isMetaPressed() ||
                (hardware && physicalKeyboard.hasShortcutModifier());
        boolean forwarded = physicalKeyboard.down(deviceId, keyCode, hardware, event.getRepeatCount(), code -> {
            if (!(focus instanceof EditText)) return true;
            if (!remoteEditor) return false;
            return !((RemoteKeyboardInput) focus).isAcceptingInput() || shortcut ||
                    code == 17 || code == 18 || code == 91 || code == 27 || code == 9 ||
                    (code >= 33 && code <= 40) || code == 45 || code == 46 || (code >= 112 && code <= 123);
        });
        if (!forwarded) return super.dispatchKeyEvent(event);
        if (remoteEditor && controls != null) controls.resetKeyboardContext();
        return true;
    }

    private void releaseKeys(){
        if(session!=null)for(int code:pressed)session.key(code,false);pressed.clear();
        physicalKeyboard.releaseAll();
    }
    private void navigateBack(){if(backAction==null)return;navigatingBack=true;try{backAction.run();}finally{navigatingBack=false;}}
    private void back(){
        if(controls!=null&&(controls.closeKeyboard()||controls.closePanel()))return;
        pageHost.finish();
        if("home".equals(page)&&tabIndex!=0){selectTab(0);return;}
        if(session!=null&&session.toolOnly&&ready&&page.equals("terminal")){
            if(detailDevice!=null)showTerminalSessions(detailDevice);else terminalScreen();return;
        }
        if(session!=null&&session.toolOnly&&ready&&page.equals("transfer")){showTransferPage(detailDevice);return;}
        if(session!=null){if(ready)confirmDisconnect();else end("");return;}
        if(backAction!=null)navigateBack();else finish();
    }
    @Override public void onWindowFocusChanged(boolean focus){super.onWindowFocusChanged(focus);if(!focus){releaseKeys();if(video!=null)video.releaseMouse();}else{applySystemBars(ready);syncLocalClipboard();}}
    @Override public void onMultiWindowModeChanged(boolean multiWindow, Configuration config){
        super.onMultiWindowModeChanged(multiWindow,config);
        if(page.equals("session"))applySystemBars(true);
    }
    // API 26–32 use this callback; API 33+ registers OnBackInvokedCallback in onCreate.
    @SuppressWarnings("deprecation")
    @android.annotation.SuppressLint("GestureBackNavigation") @Override public void onBackPressed(){back();}
    @Override public void onConfigurationChanged(Configuration config){
        super.onConfigurationChanged(config);
        releaseKeys();
        if(!page.equals("session"))updateHomeOrientation();
        else if(!isInPictureInPictureMode()&&!manualSessionOrientation)remoteOrientation.update(!isTablet()&&!isInMultiWindowMode());
        if(page.equals("session"))applySystemBars(true);
        sizePasswordDialog();
        if(privacyDialog instanceof PrivacyConsentDialog)((PrivacyConsentDialog)privacyDialog).updateSize();
        if(controls!=null&&!pictureInPictureUi)controls.post(controls::constrainPanels);
        if(video!=null)video.post(this::updatePictureInPicture);
    }
    private boolean supportsPictureInPicture(){return getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE);}
    private boolean canUsePictureInPicture(){
        if(session!=null&&session.toolOnly)return false;
        if(!supportsPictureInPicture())return false;
        android.app.AppOpsManager ops=getSystemService(android.app.AppOpsManager.class);
        int mode=ops.checkOpNoThrow(android.app.AppOpsManager.OPSTR_PICTURE_IN_PICTURE,android.os.Process.myUid(),getPackageName());
        return mode==android.app.AppOpsManager.MODE_ALLOWED||mode==android.app.AppOpsManager.MODE_DEFAULT;
    }
    private void captureBackgroundSession(){
        BackgroundSession retained=backgroundSession;if(retained==null)return;
        retained.identity=localIdentity;retained.signalState=signalState;retained.platform=hostPlatform;retained.displays=displays;
        retained.muted=muted;retained.selectedDisplay=selectedDisplay;retained.remoteServiceAvailable=remoteServiceAvailable;
        retained.clipboard=remoteClipboard;retained.videoSettings=videoSettings;retained.displayResolutions=displayResolutions;retained.receivedFile=receivedFile;
        retained.streamSettings=streamSettings;retained.systemOperations=systemOperations;retained.extensionRequest=extensionRequest;retained.systemStateRequested=systemStateRequested;retained.pendingSystemActions=pendingSystemActions;retained.pendingSystemValues=pendingSystemValues;
        retained.width=videoWidth;retained.height=videoHeight;
        retained.pendingQuickAppOps.putAll(pendingQuickAppOps);
        retained.pendingQuickCatalogDevices.putAll(pendingQuickCatalogDevices);
        retained.autoLandscape=remoteOrientation.autoLandscape();
    }
    private boolean prepareBackgroundSession(boolean inform){
        if(!ready||session==null||session.isClosed()||isFinishing()||!hasNetworkConsent())return false;
        if(backgroundSession!=null&&!backgroundSession.ended)return RemoteSessionService.current()==backgroundSession;
        BackgroundSession retained=new BackgroundSession(this,session,host,port,connectedRemote);
        backgroundSession=retained;captureBackgroundSession();retained.attach(this);session.setListener(retained);
        if(!RemoteSessionService.retain(this,retained)){
            session.setListener(this);retained.detach(this);backgroundSession=null;
            if(inform)toast(L10n.tr("后台保活未能启动，请保持应用在前台"));return false;
        }
        if(inform){
            toast(L10n.tr("已启用后台保活，可从连接通知返回或断开"));
            requestBackgroundNotifications();
        }
        return true;
    }
    private void requestBackgroundNotifications(){
        if(android.os.Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED&&!preferences.getBoolean("notificationPermissionAsked",false)){
            preferences.edit().putBoolean("notificationPermissionAsked",true).apply();
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},43);
        }
    }
    private boolean restoreBackgroundSession(){
        BackgroundSession retained=backgroundSession!=null?backgroundSession:RemoteSessionService.current();
        if(retained==null)return false;
        if(retained.ended||retained.session.isClosed()||!hasNetworkConsent()||!host.equals(retained.host)||port!=retained.port){
            retained.detach(this);retained.finish(L10n.tr("后台连接已结束，请重新连接"));backgroundSession=null;
            if(session==retained.session)end(retained.endReason);return false;
        }
        boolean rebuild=session!=retained.session||video==null||!page.equals("session");
        backgroundSession=retained;session=retained.session;
        if(retained.signaling!=null){
            signaling=retained.signaling;retained.signaling=null;signaling.setListener(this);
            signalingServer=serverKey();localIdentity=retained.identity;signalState=retained.signalState;
        }
        connectedRemote=retained.remote;
        sessionDefaults = defaultsForDevice(connectedRemote);
        hostPlatform=retained.platform;displays=retained.displays;muted=retained.muted;selectedDisplay=retained.selectedDisplay;
        remoteServiceAvailable=retained.remoteServiceAvailable;remoteClipboard=retained.clipboard;receivedFile=retained.receivedFile;
        videoSettings=retained.videoSettings;displayResolutions=retained.displayResolutions;ready=true;retained.attach(this);
        if(retained.streamSettings!=null)streamSettings=retained.streamSettings;systemOperations=retained.systemOperations;extensionRequest=Math.max(extensionRequest,retained.extensionRequest);systemStateRequested=retained.systemStateRequested;pendingSystemActions=retained.pendingSystemActions;pendingSystemValues=retained.pendingSystemValues;
        pendingQuickAppOps.clear();pendingQuickAppOps.putAll(retained.pendingQuickAppOps);
        pendingQuickCatalogDevices.clear();pendingQuickCatalogDevices.putAll(retained.pendingQuickCatalogDevices);
        if(session.toolOnly){if(rebuild)terminalScreen();retained.setBackground(false);signaling(signalState,localIdentity);for(JSONObject pendingQuick:retained.takePendingQuickApps())quickApps(pendingQuick);return true;}
        if(rebuild)sessionScreen(retained.autoLandscape);
        if(videoSettings.supported && videoSettings.requestId == 0) updateVideoSettings(videoSettings.selection, 0);
        if(retained.width>0&&retained.height>0)videoSize(retained.width,retained.height);
        if(controls!=null){controls.setHostPlatform(hostPlatform);controls.setMuted(muted);controls.videoSettings(videoSettings);controls.displayResolutions(displayResolutions,selectedDisplay);controls.fileStatus(retained.fileStatus,receivedFile!=null);}
        retained.setBackground(false);if(controls!=null)controls.extensionCapabilities(systemOperations,streamSettings.supported,streamSettings.appliedBitrate);signaling(signalState,localIdentity);
        return true;
    }
    private android.app.PictureInPictureParams pictureInPictureParams(){
        return pictureInPicture.parameters(video==null||pictureInPictureUi||isInPictureInPictureMode()?null:video.pictureInPictureBounds());
    }
    private void updatePictureInPicture(){
        if(!supportsPictureInPicture()||isDestroyed())return;
        try{setPictureInPictureParams(pictureInPictureParams());}
        catch(IllegalArgumentException|IllegalStateException error){android.util.Log.w("CrossDesk","Picture in Picture parameters unavailable",error);}
    }
    private void enterRemotePictureInPicture(){
        if(isInPictureInPictureMode())return;
        if(!canUsePictureInPicture()){
            prepareBackgroundSession(false);return;
        }
        if(!pictureInPicture.canEnter()||session==null||session.isClosed()||isFinishing())return;
        android.app.PictureInPictureParams params=pictureInPictureParams();
        setPictureInPictureUi(true);
        boolean entered=false;
        try{entered=enterPictureInPictureMode(params);}
        catch(IllegalArgumentException|IllegalStateException error){android.util.Log.w("CrossDesk","Picture in Picture could not start",error);}
        if(!entered){setPictureInPictureUi(false);prepareBackgroundSession(false);}
    }
    private void setPictureInPictureUi(boolean value){
        pictureInPictureUi=value;
        if(value){releaseKeys();hideKeyboard();pageHost.finish();if(disconnectDialog!=null)disconnectDialog.dismiss();if(remoteUpdateDialog!=null)remoteUpdateDialog.dismiss();}
        if(controls!=null)controls.setPictureInPicture(value);
        if(video!=null)video.setPictureInPicture(value);
        if(safeArea!=null)safeArea.requestApplyInsets();
    }
    @Override protected void onUserLeaveHint(){
        super.onUserLeaveHint();
        if(documentSession!=null)return;
        if(!canUsePictureInPicture()||!pictureInPicture.canEnter())prepareBackgroundSession(false);
        else if(android.os.Build.VERSION.SDK_INT<31)enterRemotePictureInPicture();
    }
    @Override public void onPictureInPictureModeChanged(boolean active,Configuration config){
        super.onPictureInPictureModeChanged(active,config);if(active)enteredPictureInPicture=true;setPictureInPictureUi(active);
        if(!active&&video!=null)video.post(this::updatePictureInPicture);
    }
    @android.annotation.TargetApi(31)
    @Override public void onPictureInPictureUiStateChanged(android.app.PictureInPictureUiState state){
        super.onPictureInPictureUiStateChanged(state);
        if(android.os.Build.VERSION.SDK_INT>=35&&state.isTransitioningToPip())setPictureInPictureUi(true);
    }
    @Override protected void onResume(){super.onResume();resumed=true;verifySignaling();privacyChanged();if(!isInPictureInPictureMode())enteredPictureInPicture=false;setPictureInPictureUi(isInPictureInPictureMode());updatePictureInPicture();if(ready&&!canUsePictureInPicture())prepareBackgroundSession(true);if(backgroundSession!=null)requestBackgroundNotifications();}
    // onStart marks a new visit; focus/resume callbacks must not reopen a refused notice.
    @Override protected void onPause(){resumed=false;releaseKeys();if(controls!=null)controls.cancelMouseInput();if(video!=null)video.releaseMouse();super.onPause();}
    @Override protected void onStart(){super.onStart();mainHandler.removeCallbacks(idleSignalStop);foreground=true;restoreBackgroundSession();appUpdates.setEnabled(preferences.getBoolean("networkConsent",false));if(!preferences.getBoolean("networkConsent",false))consent(this::renderSignaling);ensureSignaling();showConnectionMessage();}
    @Override protected void onStop(){if(session!=null&&session.toolOnly)session.terminal.changed=()->{};dismissPrivacyUnlockDialog();if(controls!=null)controls.closeKeyboard();foreground=false;appUpdates.setEnabled(false);if(privacyDialog!=null)privacyDialog.dismiss();pageHost.finish();
        if(connectionDialog!=null)connectionDialog.dismiss();
        // Closing native PiP is an explicit end, not a request for invisible
        // fallback. An unavailable/failed PiP can hand its live session off.
        if(!isFinishing()&&!enteredPictureInPicture&&ready&&(backgroundSession!=null||documentSession==null)&&prepareBackgroundSession(false)){
            captureBackgroundSession();backgroundSession.detach(this);backgroundSession.setBackground(true);
            backgroundSession.signaling=signaling;
            if(signaling!=null){signaling.setListener(backgroundSession);signaling=null;}
            mainHandler.removeCallbacks(presenceTick);recentPresence.setConnected(false,android.os.SystemClock.elapsedRealtime());announcementInbox.setConnected(false);
            cancelDisplayResolutionTimeout();if(displayResolutions.pending)displayResolutions.expire(displayResolutions.requested.id);
            cancelVideoSettingsTimeout();if(videoSettings.pending)videoSettings.expire(videoSettings.requestId);
            resetRemoteVersionCheck();if(disconnectDialog!=null)disconnectDialog.dismiss();
        }else if(documentSession==null||documentSession!=session||isFinishing()){
            if(session==null&&!isFinishing()){
                mainHandler.removeCallbacks(presenceTick);recentPresence.setConnected(false,android.os.SystemClock.elapsedRealtime());
                mainHandler.removeCallbacks(idleSignalStop);mainHandler.postDelayed(idleSignalStop,15000);
            }else{if(session!=null)end(isFinishing()?"":L10n.tr("远程窗口已关闭，或后台保活未能启动，会话已结束"));stopSignaling();}
        }
        super.onStop();}
    @Override protected void onDestroy(){releaseKeys();getSystemService(ClipboardManager.class).removePrimaryClipChangedListener(clipboardListener);mainHandler.removeCallbacks(idleSignalStop);getSystemService(InputManager.class).unregisterInputDeviceListener(inputDevices);getSystemService(android.net.ConnectivityManager.class).unregisterNetworkCallback(signalingNetwork);dismissPrivacyUnlockDialog();mainHandler.removeCallbacks(documentTimeout);documentSession=null;documentToSave=null;appUpdates.setEnabled(false);pageHost.finish();resetRemoteVersionCheck();cancelVideoSettingsTimeout();cancelDisplayResolutionTimeout();previews.removeListener(previewChanged);if(privacyDialog!=null)privacyDialog.dismiss();if(previewDialog!=null)previewDialog.dismiss();announcementInbox.close();if(disconnectDialog!=null)disconnectDialog.dismiss();if(passwordDialog!=null)passwordDialog.dismiss();if(progressDialog!=null)progressDialog.dismiss();
        if(connectionDialog!=null)connectionDialog.dismiss();
        boolean retained=!isFinishing()&&backgroundSession!=null&&!backgroundSession.ended&&RemoteSessionService.current()==backgroundSession;
        if(backgroundSession!=null){
            backgroundSession.detach(this);
            if(!retained)backgroundSession.finish("");
        }
        if(!retained){if(session!=null)session.close();stopSignaling();}else{mainHandler.removeCallbacks(presenceTick);session=signaling=null;}
        remoteOrientation.end();super.onDestroy();}
}
