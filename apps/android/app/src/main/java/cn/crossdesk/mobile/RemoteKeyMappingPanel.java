package cn.crossdesk.mobile;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Transparent runtime keys and a separate local scheme editor over the live desktop. */
@android.annotation.SuppressLint("ViewConstructor")
final class RemoteKeyMappingPanel extends FrameLayout {
    private static final int PANEL = 0xF0222329, TILE = 0xFF55565E;
    private static final int TEXT = 0xFFF7F7FA, MUTED = 0xFFB7B8C1, ACCENT = 0xFF3B78FF;
    private final MobileUi ui;
    private final RemoteKeyMappings store;
    private final SessionControls.Actions actions;
    private final Runnable changed;
    private final SharedPreferences appearance;
    private final RemoteKeyMappings.HeldInputs held;
    private final RemoteKeyMappings.MacroRunner macroRunner;
    private final ArrayList<TextView> runtimeKeys = new ArrayList<>();
    private String platform;
    private boolean pageOpen, editing, rendering;
    private float keyOpacity = .75f, keyScale = 1f;
    private boolean haptic = true, autoHideKeys=true;
    private final Runnable fadeKeys=this::fadeRuntimeKeys;
    private void fadeRuntimeKeys(){if(!pageOpen&&store.sessionEnabled()&&held.isEmpty()&&!macroRunner.isRunning())for(TextView key:runtimeKeys)key.setAlpha(Math.min(keyOpacity,.25f));}
    private void wakeKeys(){removeCallbacks(fadeKeys);for(TextView key:runtimeKeys)key.setAlpha(keyOpacity);if(autoHideKeys&&!pageOpen)postDelayed(fadeKeys,3000);}
    private int inputGeneration;
    private FrameLayout keyArea;
    private RemoteKeyMappings.Profile draftProfile;
    private ArrayList<RemoteKeyMappings.Entry> draft;
    private EditText draftName;
    private AlertDialog localDialog;
    private FrameLayout pickerLayer;
    private boolean managerOfficial;
    private String managerSearch="";
    private final ArrayList<RemoteKeyMappings.Step> chordSelection=new ArrayList<>();
    private int pickerTab;
    private boolean pickerCombo, pickerNumpad;
    private RemoteKeyMappings.Entry pickerExisting;
    // Child step/JSON dialogs never replace localDialog: closing one must not
    // lose ownership of the staged macro editor or leak it across lifecycle.
    private final ArrayList<AlertDialog> macroChildDialogs=new ArrayList<>();
    private boolean dismissingMacroChildren;

    RemoteKeyMappingPanel(Context context, MobileUi ui, RemoteKeyMappings store,
                          String platform, SessionControls.Actions actions, Runnable changed) {
        super(context);
        this.ui = ui; this.store = store; this.actions = actions; this.changed = changed;
        RemoteKeyMappings.HeldInputs.Output output=new RemoteKeyMappings.HeldInputs.Output(){
            public void key(int code,boolean down){actions.mappedKey(code,down);}
            public void pointer(int flag,int wheel){actions.mappedPointer(flag,wheel);}
        };
        held=new RemoteKeyMappings.HeldInputs(output);
        macroRunner=new RemoteKeyMappings.MacroRunner(held,output,new RemoteKeyMappings.MacroRunner.Scheduler(){
            public void post(Runnable task,long delay){postDelayed(task,delay);}
            public void remove(Runnable task){removeCallbacks(task);}
        });
        this.platform = RemoteShortcuts.platform(platform);
        appearance = context.getSharedPreferences("remote_session_ui_v1", Context.MODE_PRIVATE);
        setMotionEventSplittingEnabled(true); setClipChildren(false);
        store.beginSession();actions.sessionOption("mappingActive",false); readAppearance(); setVisibility(GONE);
    }
    FrameLayout createRuntimeOverlay() { return this; }
    boolean isPageOpen() { return pageOpen; }
    boolean sessionEnabled() { return store.sessionEnabled(); }
    boolean mappingEnabled() { return store.sessionEnabled(); }

    /** Call again if this instance is reused by another remote connection. */
    void beginSession() {
        cancelInput(); dismissLocalDialog(); store.beginSession(); pageOpen = editing = false;
        draft = null; draftProfile = null; removeAllViews(); runtimeKeys.clear(); keyArea = null;
        setVisibility(GONE);actions.sessionOption("mappingActive",false); changed.run();
    }
    void setPlatform(String value) {
        String next = RemoteShortcuts.platform(value);
        if (next.equals("unknown") || platform.equals(next)) return;
        cancelInput(); platform = next;
        if (pageOpen) openMappingPage(false); else if (store.sessionEnabled()) showRuntime();
    }
    void setEnabledForSession(boolean enabled) {
        if (store.sessionEnabled() == enabled) return;
        cancelInput(); store.setSessionEnabled(enabled);actions.sessionOption("mappingActive",enabled);
        if (!pageOpen) showRuntime();
        changed.run();
    }
    void mappingToggle(LinearLayout group) {
        LinearLayout row = ui.row(); row.setMinimumHeight(ui.dp(64));
        row.setPadding(ui.dp(14), ui.dp(10), ui.dp(12), ui.dp(10));
        LinearLayout labels = ui.column(); labels.addView(text(L10n.tr("启用按键映射"), 15, false)); ui.gap(labels, 4);
        TextView hint = text(L10n.tr("重新连接时默认关闭"), 11, false); hint.setTextColor(MUTED); labels.addView(hint);
        LinearLayout.LayoutParams labelSize = new LinearLayout.LayoutParams(0, -2, 1); labelSize.rightMargin = ui.dp(12); row.addView(labels, labelSize);
        Switch toggle = new Switch(getContext()); toggle.setContentDescription(L10n.tr("启用按键映射")); toggle.setChecked(store.sessionEnabled());
        toggle.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        toggle.setTrackTintList(new ColorStateList(new int[][]{new int[]{android.R.attr.state_checked},new int[]{}}, new int[]{ACCENT,0xFF3A3B42}));
        toggle.setOnCheckedChangeListener((button, checked) -> setEnabledForSession(checked));
        row.addView(toggle, ui.size(52,48)); row.setOnClickListener(v -> toggle.performClick()); group.addView(row);
    }
    void refreshAppearance() {
        cancelInput(); readAppearance();
        if (pageOpen && editing) renderEditorKeys(); else if (!pageOpen && store.sessionEnabled()) showRuntime();
    }
    private void readAppearance() {
        keyOpacity = optionFloat("keyOpacity", .75f, .15f, 1f);
        keyScale = optionFloat("keyScale", 1f, .6f, 1.6f);
        haptic = appearance.getBoolean("haptic", true);
        autoHideKeys=appearance.getBoolean("autoHideKeys",true);
    }
    private float optionFloat(String key, float fallback, float min, float max) {
        Object raw = appearance.getAll().get(key);
        float value = raw instanceof Number ? ((Number)raw).floatValue() : fallback;
        return Float.isFinite(value) ? Math.max(min, Math.min(max, value)) : fallback;
    }

    void showPage(boolean edit) { openMappingPage(edit); }
    void openMappingPage(boolean edit) {
        cancelInput(); dismissLocalDialog(); pageOpen = true; editing = edit; setVisibility(VISIBLE);
        setClickable(false); setFocusable(false); setBackgroundColor(Color.TRANSPARENT);
        closePicker();removeAllViews(); runtimeKeys.clear(); keyArea = null;
        if (edit) buildEditor(store.current(platform)); else buildManager();
        changed.run();
    }
    boolean closePage() { if (!pageOpen) return false; if(pickerLayer!=null){closePicker();return true;}hidePage(); return true; }
    void hidePage() {
        cancelInput(); dismissLocalDialog();closePicker(); pageOpen = editing = false; draft = null; draftProfile = null;
        showRuntime(); changed.run();
    }
    private void showRuntime() {
        cancelInput(); removeAllViews(); runtimeKeys.clear(); keyArea = null;
        setBackgroundColor(Color.TRANSPARENT); setClickable(false); setFocusable(false);
        if (!store.sessionEnabled()) { setVisibility(GONE); return; }
        setVisibility(VISIBLE);
        for (RemoteKeyMappings.Entry entry : store.current(platform).entries) {
            TextView key = keyView(entry); key.setTag(entry);
            if(entry.joystick())bindJoystick(key,entry);else bindRuntimeKey(key, entry);
            runtimeKeys.add(key); addView(key, new LayoutParams(keySize(entry), keySize(entry)));
        }
        requestLayout();wakeKeys();
    }
    private int keySize() { return Math.max(ui.dp(38), Math.round(ui.dp(44) * keyScale)); }
    private int keySize(RemoteKeyMappings.Entry entry){return entry.joystick()?Math.round(keySize()*2.5f):keySize();}
    private TextView keyView(RemoteKeyMappings.Entry entry) {
        String caption=entry.chord()?entry.chord(platform):entry.joystick()?(RemoteKeyMappings.Entry.WASD.equals(entry.kind)?"W\nA     ●     D\nS":"↑\n←     ●     →\n↓"):entry.name + (entry.name.equals(entry.chord(platform)) ? "" : "\n" + entry.chord(platform));
        TextView key = text(caption, entry.joystick()?19:12, false);
        key.setGravity(Gravity.CENTER); key.setMaxLines(entry.joystick()?3:2); key.setPadding(ui.dp(4), ui.dp(2), ui.dp(4), ui.dp(2));
        key.setTextColor(TEXT); key.setAlpha(keyOpacity); key.setClickable(true); key.setFocusable(true);
        key.setContentDescription(entry.name + ", " + entry.chord(platform)); keyFace(key, false);
        return key;
    }
    private void keyFace(TextView key, boolean pressed) { key.setBackground(ui.outlined(pressed ? 0xC43B78FF : 0xA5202329, pressed ? 0xFF8DB3FF : 0x887C8391, 99)); }
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private void bindRuntimeKey(TextView key, RemoteKeyMappings.Entry entry) {
        key.setOnClickListener(v -> {
            if (!store.sessionEnabled()) return;
            if(entry.macro()){if(macroRunner.isRunning())macroRunner.cancel();else macroRunner.start(entry.steps);}else{press(entry); release(entry);} feedback(key);
        });
        key.setOnTouchListener(new OnTouchListener() {
            boolean active; int pointer = -1, generation;
            final Runnable repeat=()->repeatScroll();
            void repeatScroll(){if(!active||generation!=inputGeneration||!store.sessionEnabled()||pageOpen)return;actions.mappedPointer(7,entry.key);key.postDelayed(repeat,90);}
            public boolean onTouch(View view, MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    if (!store.sessionEnabled() || pageOpen) return false;
                    active = true; pointer = event.getPointerId(0); generation = inputGeneration;
                    if(entry.macro()){if(macroRunner.isRunning())macroRunner.cancel();else macroRunner.start(entry.steps);}else press(entry);
                    if(RemoteKeyMappings.Entry.SCROLL.equals(entry.kind))key.postDelayed(repeat,350);
                    keyFace(key, true); feedback(key);wakeKeys(); return true;
                }
                if (!active || generation != inputGeneration) { active = false;key.removeCallbacks(repeat); return true; }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL ||
                    action == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.getActionIndex()) == pointer) {
                    if(action==MotionEvent.ACTION_CANCEL&&entry.macro())macroRunner.cancel();
                    release(entry); active = false;pointer = -1;key.removeCallbacks(repeat); keyFace(key, false);wakeKeys();
                }
                return true;
            }
        });
    }
    private void feedback(View key) { if (haptic) key.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); }
    private void press(RemoteKeyMappings.Entry entry) {
        if(entry.macro())return;
        if(entry.chord()){for(RemoteKeyMappings.Step step:entry.steps){if(RemoteKeyMappings.Entry.MOUSE.equals(step.kind))held.button(step.key,true);else held.key(step.key,true);}return;}
        if(RemoteKeyMappings.Entry.MOUSE.equals(entry.kind)){held.button(entry.key,true);return;}
        if(RemoteKeyMappings.Entry.SCROLL.equals(entry.kind)){actions.mappedPointer(7,entry.key);return;}
        for (int modifier : entry.modifiers) held.key(modifier,true);
        held.key(entry.key,true);
    }
    private void release(RemoteKeyMappings.Entry entry) {
        if(entry.chord()){for(int i=entry.steps.size()-1;i>=0;i--){RemoteKeyMappings.Step step=entry.steps.get(i);if(RemoteKeyMappings.Entry.MOUSE.equals(step.kind))held.button(step.key,false);else held.key(step.key,false);}return;}
        if(RemoteKeyMappings.Entry.MOUSE.equals(entry.kind)){held.button(entry.key,false);return;}
        if(!RemoteKeyMappings.Entry.KEY.equals(entry.kind))return;
        held.key(entry.key,false);
        for (int i = entry.modifiers.length - 1; i >= 0; i--) held.key(entry.modifiers[i],false);
    }
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private void bindJoystick(TextView key,RemoteKeyMappings.Entry entry){
        key.setOnTouchListener(new OnTouchListener(){int activePointer=-1,mask,generation;final int[] codes=entry.directions();
            void update(int next){for(int i=0;i<4;i++)if((mask&(1<<i))!=0&&(next&(1<<i))==0)held.key(codes[i],false);for(int i=0;i<4;i++)if((mask&(1<<i))==0&&(next&(1<<i))!=0)held.key(codes[i],true);mask=next;keyFace(key,next!=0);}
            public boolean onTouch(View v,MotionEvent e){
                int action=e.getActionMasked();
                if(action==MotionEvent.ACTION_DOWN){if(!store.sessionEnabled()||pageOpen)return false;activePointer=e.getPointerId(0);generation=inputGeneration;mask=0;feedback(key);}
                if(activePointer<0||generation!=inputGeneration){activePointer=-1;mask=0;return true;}
                if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL||action==MotionEvent.ACTION_POINTER_UP&&e.getPointerId(e.getActionIndex())==activePointer){update(0);activePointer=-1;wakeKeys();return true;}
                int index=e.findPointerIndex(activePointer);if(index<0){update(0);activePointer=-1;return true;}
                float radius=Math.max(1,Math.min(key.getWidth(),key.getHeight())/2f);
                update(RemoteKeyMappings.directionMask((e.getX(index)-key.getWidth()/2f)/radius,(e.getY(index)-key.getHeight()/2f)/radius));wakeKeys();return true;
            }
        });
    }
    void cancelInput() {
        inputGeneration++;macroRunner.cancel();held.cancel();
        for (TextView key : runtimeKeys) keyFace(key, false);
    }
    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (!pageOpen) for (TextView key : runtimeKeys) position(key, (RemoteKeyMappings.Entry)key.getTag(), getWidth(), getHeight());
    }
    private void position(View key, RemoteKeyMappings.Entry entry, int width, int height) {
        float margin = ui.dp(6), maxX = Math.max(margin, width - key.getMeasuredWidth() - margin), maxY = Math.max(margin, height - key.getMeasuredHeight() - margin);
        key.setX(Math.max(margin, Math.min(maxX, entry.x * width - key.getMeasuredWidth() / 2f)));
        key.setY(Math.max(margin, Math.min(maxY, entry.y * height - key.getMeasuredHeight() / 2f)));
    }
    @Override protected void onVisibilityChanged(View changedView, int visibility) { super.onVisibilityChanged(changedView, visibility); if (visibility != VISIBLE && held != null) cancelInput(); }
    @Override public void onWindowFocusChanged(boolean focused) { super.onWindowFocusChanged(focused); if (!focused) cancelInput(); }
    @Override protected void onWindowVisibilityChanged(int visibility){super.onWindowVisibilityChanged(visibility);if(visibility!=VISIBLE&&macroChildDialogs!=null)dismissLocalDialog();}
    @Override protected void onDetachedFromWindow() { removeCallbacks(fadeKeys);cancelInput(); dismissLocalDialog(); super.onDetachedFromWindow(); }

    private void buildManager() {
        pageOpen=true;editing=false;draftProfile=null;draft=null;
        LinearLayout shell = ui.column(); shell.setClickable(true); shell.setBackgroundColor(0xFFF3F4F8); addView(shell, new LayoutParams(-1, -1));
        LinearLayout header = ui.row();header.setBackgroundColor(Color.WHITE);header.setPadding(ui.dp(40),ui.dp(8),ui.dp(40),ui.dp(8));TextView close=button("×",this::hidePage);close.setTextColor(0xFF7A7D84);header.addView(close,ui.size(44,44));
        TextView title=text("操控方案",19,true);title.setTextColor(0xFF10121B);title.setGravity(Gravity.CENTER);header.addView(title,new LinearLayout.LayoutParams(0,ui.dp(44),1));header.addView(new View(getContext()),ui.size(44,1));shell.addView(header);
        LinearLayout tabs=ui.row();tabs.setGravity(Gravity.CENTER_VERTICAL);tabs.setBackgroundColor(Color.WHITE);tabs.setPadding(ui.dp(44),ui.dp(4),ui.dp(44),ui.dp(18));
        TextView official=button("内置方案",()->{managerOfficial=true;openMappingPage(false);});official.setTextColor(managerOfficial?ACCENT:0xFF66666D);official.setBackgroundColor(Color.TRANSPARENT);tabs.addView(official,ui.size(100,44));TextView mine=button("我的方案",()->{managerOfficial=false;openMappingPage(false);});mine.setTextColor(!managerOfficial?ACCENT:0xFF66666D);mine.setBackgroundColor(Color.TRANSPARENT);tabs.addView(mine,ui.size(100,44));tabs.addView(new View(getContext()),new LinearLayout.LayoutParams(0,1,1));
        addManagerAction(tabs,"搜索","search",()->searchProfiles(),0xFFE8ECEF,0xFF10121B);
        addManagerAction(tabs,"导入","download",this::importScheme,ACCENT,Color.WHITE);
        addManagerAction(tabs,"新建","plus",this::newProfile,ACCENT,Color.WHITE);shell.addView(tabs);
        ScrollView scroll=new ScrollView(getContext());LinearLayout grid=ui.column();grid.setPadding(ui.dp(44),ui.dp(20),ui.dp(44),ui.dp(18));scroll.addView(grid);shell.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        List<RemoteKeyMappings.Profile> profiles=new ArrayList<>(store.profiles(platform));profiles.removeIf(p->!p.name.toLowerCase(java.util.Locale.ROOT).contains(managerSearch.toLowerCase(java.util.Locale.ROOT))||managerOfficial&&!p.id.startsWith("default-"));String current=store.current(platform).id;
        int columns=getResources().getConfiguration().orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE?2:1;
        for (int i = 0; i < profiles.size(); i += columns) {
            LinearLayout line = ui.row();
            for (int j = i; j < i + columns; j++) {
                LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, -2, 1); if (j > i) cell.leftMargin = ui.dp(12);
                if (j >= profiles.size()) { line.addView(new View(getContext()), cell); continue; }
                RemoteKeyMappings.Profile profile = profiles.get(j);
                LinearLayout card=ui.row();card.setPadding(ui.dp(16),ui.dp(2),ui.dp(8),ui.dp(2));card.setMinimumHeight(ui.dp(50));card.setBackground(ui.outlined(Color.WHITE,profile.id.equals(current)?ACCENT:Color.WHITE,9));
                ImageView glyph=new ImageView(getContext());glyph.setImageDrawable(RemoteControlIcons.drawable(getContext(),"keyboard",0xFF11141D));LinearLayout.LayoutParams gp=ui.size(28,28);gp.rightMargin=ui.dp(12);card.addView(glyph,gp);TextView name=text(profile.name,17,false);name.setTextColor(0xFF11141D);name.setMaxLines(1);name.setGravity(Gravity.CENTER_VERTICAL);card.addView(name,new LinearLayout.LayoutParams(0,ui.dp(44),1));
                TextView more=button("⋮",()->profileActions(profile));more.setTextColor(0xFF11141D);more.setBackgroundColor(Color.TRANSPARENT);card.addView(more,ui.size(40,44));
                card.setOnClickListener(v -> { store.select(platform, profile.id); hidePage(); }); line.addView(card, cell);
            }
            grid.addView(line); ui.gap(grid,20);
        }
    }
    private void addManagerAction(LinearLayout parent,String title,String icon,Runnable action,int bg,int fg){LinearLayout box=ui.row();box.setGravity(Gravity.CENTER);ImageView image=new ImageView(getContext());image.setImageDrawable(RemoteControlIcons.drawable(getContext(),icon,fg));box.addView(image,ui.size(20,20));TextView label=button(title,action);label.setTextColor(fg);label.setBackgroundColor(Color.TRANSPARENT);box.addView(label,ui.size(-2,42));box.setBackground(ui.background(bg,24));LinearLayout.LayoutParams p=ui.size(title.equals("新建")?96:88,42);p.leftMargin=ui.dp(14);parent.addView(box,p);}
    private void searchProfiles(){EditText search=new EditText(getContext());search.setSingleLine();search.setText(managerSearch);search.setHint("搜索方案名称");dismissLocalDialog();localDialog=new AlertDialog.Builder(getContext()).setTitle("搜索操控方案").setView(search).setNegativeButton("取消",null).setNeutralButton("清空",(d,w)->{managerSearch="";openMappingPage(false);}).setPositiveButton("搜索",(d,w)->{managerSearch=search.getText().toString().trim();openMappingPage(false);}).show();}
    private void profileActions(RemoteKeyMappings.Profile profile) {
        localDialog = new AlertDialog.Builder(getContext()).setTitle(profile.name).setItems(new String[]{L10n.tr("使用方案"), L10n.tr("编辑方案"), L10n.tr("导出方案"), L10n.tr("删除方案")}, (d, index) -> {
            if (index == 0) { store.select(platform, profile.id); hidePage(); }
            else if (index == 1) { store.select(platform, profile.id); openMappingPage(true); }
            else if(index==2)exportScheme(profile);
            else if (store.profiles(platform).size() <= 1) toast(L10n.tr("至少保留一个操控方案"));
            else { store.deleteProfile(platform, profile.id); openMappingPage(false); }
        }).show();
    }
    private void newProfile() {
        EditText name = new EditText(getContext()); name.setSingleLine(); name.setHint(L10n.tr("方案名称")); name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(64)});
        localDialog = new AlertDialog.Builder(getContext()).setTitle(L10n.tr("新建方案")).setView(name).setNegativeButton(L10n.tr("取消"),null).setPositiveButton(L10n.tr("创建"),null).create();
        localDialog.setOnShowListener(d -> localDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String error = store.saveProfile(platform, null, name.getText().toString(), new ArrayList<>());
            if (!error.isEmpty()) { name.setError(error); return; } dismissLocalDialog(); openMappingPage(true);
        })); localDialog.show();
    }
    private void buildEditor(RemoteKeyMappings.Profile profile) {
        draftProfile = profile; draft = new ArrayList<>(profile.entries);
        FrameLayout shell = new FrameLayout(getContext()); shell.setClickable(true); shell.setBackgroundColor(0x33000000); addView(shell,new LayoutParams(-1,-1));
        LinearLayout editor=ui.column();editor.setBackgroundColor(0xFF101012);shell.addView(editor,new LayoutParams(-1,-1));
        keyArea = new FrameLayout(getContext()); keyArea.setClickable(true);keyArea.setBackgroundColor(0x992A2B31);editor.addView(keyArea,new LinearLayout.LayoutParams(-1,0,1));
        HorizontalScrollView toolbarScroll = new HorizontalScrollView(getContext()); toolbarScroll.setHorizontalScrollBarEnabled(false); toolbarScroll.setFillViewport(true);
        LinearLayout toolbar = ui.row(); toolbar.setPadding(ui.dp(28),ui.dp(7),ui.dp(28),ui.dp(7)); toolbar.setBackgroundColor(0x22000000); toolbarScroll.addView(toolbar); shell.addView(toolbarScroll,new LayoutParams(-1,ui.dp(50),Gravity.TOP));
        draftName = new EditText(getContext()); draftName.setText(profile.name); draftName.setTextColor(TEXT); draftName.setSingleLine(); draftName.setTextSize(14); draftName.setPadding(ui.dp(8),0,ui.dp(8),0); draftName.setBackground(ui.background(0xFF353841,8)); draftName.setFilters(new InputFilter[]{new InputFilter.LengthFilter(64)}); toolbar.addView(draftName,ui.size(150,44));
        View spacer=new View(getContext());toolbar.addView(spacer,new LinearLayout.LayoutParams(0,1,1));
        addToolbarButton(toolbar,"+ "+L10n.tr("单个按键"),()->openKeyPicker(null,false));
        addToolbarButton(toolbar,"+ "+L10n.tr("鼠标与轮盘"),()->editPointerEntry(null));
        addToolbarButton(toolbar,"+ "+L10n.tr("宏按键"),()->editMacro(null));
        addToolbarButton(toolbar,"+ "+L10n.tr("组合键"),()->openKeyPicker(null,true));
        addToolbarButton(toolbar,L10n.tr("3D视角控制"),this::openViewSettings);
        addToolbarButton(toolbar,L10n.tr("清空"),()->{draft.clear();renderEditorKeys();});
        addToolbarButton(toolbar,L10n.tr("取消"),()->openMappingPage(false));
        TextView save=button(L10n.tr("保存"),this::saveDraft);save.setBackground(ui.background(ACCENT,8));LinearLayout.LayoutParams saveSize=ui.size(70,44);saveSize.leftMargin=ui.dp(8);toolbar.addView(save,saveSize);
        keyArea.addOnLayoutChangeListener((view,l,t,r,b,ol,ot,or,ob)->{ if(!rendering) positionEditorKeys(); }); renderEditorKeys();
    }
    private void addToolbarButton(LinearLayout toolbar,String title,Runnable action) {
        TextView button=button(title,action);button.setPadding(ui.dp(12),0,ui.dp(12),0);button.setBackground(ui.background(title.equals("保存")?ACCENT:0xFF30343D,5));LinearLayout.LayoutParams size=ui.size(-2,42);size.leftMargin=ui.dp(8);toolbar.addView(button,size);
    }
    private void renderEditorKeys() {
        if (!editing || keyArea == null || draft == null) return;
        rendering=true;keyArea.removeAllViews();
        for(RemoteKeyMappings.Entry entry:draft){TextView key=keyView(entry);key.setTag(entry);key.setAlpha(Math.max(.6f,keyOpacity));bindEditorKey(key,entry);keyArea.addView(key,new LayoutParams(keySize(entry),keySize(entry)));}
        if(draft.isEmpty()){TextView empty=text(L10n.tr("添加按键后可拖动调整位置，点击按键可编辑。"),14,false);empty.setGravity(Gravity.CENTER);empty.setTextColor(MUTED);keyArea.addView(empty,new LayoutParams(-1,-1));}
        rendering=false;keyArea.post(this::positionEditorKeys);
    }
    private void positionEditorKeys(){if(keyArea==null||draft==null)return;for(int i=0;i<keyArea.getChildCount();i++){View key=keyArea.getChildAt(i);if(key.getTag() instanceof RemoteKeyMappings.Entry)position(key,(RemoteKeyMappings.Entry)key.getTag(),keyArea.getWidth(),keyArea.getHeight());}}
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private void bindEditorKey(TextView key,RemoteKeyMappings.Entry entry){
        key.setOnClickListener(v->{RemoteKeyMappings.Entry current=(RemoteKeyMappings.Entry)key.getTag();if(current.macro())editMacro(current);else if(current.chord()||RemoteKeyMappings.Entry.KEY.equals(current.kind))openKeyPicker(current,current.chord()||current.modifiers.length>0);else editPointerEntry(current);});
        key.setOnTouchListener(new OnTouchListener(){float startX,startY,originX,originY;boolean moved;
            public boolean onTouch(View view,MotionEvent event){
                switch(event.getActionMasked()){
                    case MotionEvent.ACTION_DOWN:startX=event.getRawX();startY=event.getRawY();originX=key.getX();originY=key.getY();moved=false;return true;
                    case MotionEvent.ACTION_MOVE:float dx=event.getRawX()-startX,dy=event.getRawY()-startY;if(Math.hypot(dx,dy)>ui.dp(4))moved=true;if(moved){key.setX(clamp(originX+dx,0,keyArea.getWidth()-key.getWidth()));key.setY(clamp(originY+dy,0,keyArea.getHeight()-key.getHeight()));}return true;
                    case MotionEvent.ACTION_UP:if(!moved)key.performClick();else{RemoteKeyMappings.Entry positioned=entry.at((key.getX()+key.getWidth()/2f)/Math.max(1,keyArea.getWidth()),(key.getY()+key.getHeight()/2f)/Math.max(1,keyArea.getHeight()));replaceDraft(positioned);key.setTag(positioned);}return true;
                    default:return true;
                }
            }
        });
    }
    private void replaceDraft(RemoteKeyMappings.Entry value){for(int i=0;i<draft.size();i++)if(draft.get(i).id.equals(value.id)){draft.set(i,value);return;}}
    private void saveDraft(){String error=store.saveProfile(platform,draftProfile.id,draftName.getText().toString(),draft);if(!error.isEmpty()){draftName.setError(error);return;}hidePage();}
    private int screenPx(float fraction,boolean horizontal){return Math.round((horizontal?getWidth():getHeight())*fraction);}
    private String mappingKeyName(int code){String label=RemoteShortcuts.keyName(code,platform);if(!label.isEmpty())return label;if(code>=96&&code<=105)return "Num "+(code-96);return switch(code){case 106->"Num *";case 107->"Num +";case 109->"Num -";case 110->"Num .";case 111->"Num /";case 16->"Shift";case 17->"Ctrl";case 18->"Alt";case 20->"Caps";case 91->"Win";case 93->"Menu";case 44->"Prtsc";case 145->"Scroll";case 19->"Pause";case 192->"`";case 189->"-";case 187->"=";case 219->"[";case 221->"]";case 220->"\\";case 186->";";case 222->"'";case 188->",";case 190->".";case 191->"/";default->"Key "+code;};}
    private void closePicker(){if(pickerLayer!=null){removeView(pickerLayer);pickerLayer=null;}}
    private void openKeyPicker(RemoteKeyMappings.Entry existing,boolean combo){
        if(draft==null)return;if(existing==null&&draft.size()>=RemoteKeyMappings.MAX_ENTRIES){toast("每个方案最多保存32个按键");return;}
        cancelInput();closePicker();pickerExisting=existing;pickerCombo=combo;pickerTab=0;chordSelection.clear();
        if(existing!=null&&combo){if(existing.chord())chordSelection.addAll(existing.steps);else{for(int mod:existing.modifiers)chordSelection.add(new RemoteKeyMappings.Step("key",mod,new int[0],0,0));chordSelection.add(new RemoteKeyMappings.Step("key",existing.key,new int[0],0,0));}}
        renderPicker();
    }
    private void renderPicker(){
        closePicker();pickerLayer=new FrameLayout(getContext());pickerLayer.setClickable(true);pickerLayer.setBackgroundColor(0xFF101012);addView(pickerLayer,new LayoutParams(-1,-1));
        LinearLayout shell=ui.column();pickerLayer.addView(shell,new LayoutParams(-1,-1));
        LinearLayout top=ui.row();top.setPadding(screenPx(.055f,true),0,screenPx(.033f,true),0);top.setBackgroundColor(0xFF101012);
        top.addView(button("‹",this::closePicker),ui.size(44,-1));TextView title=text(pickerCombo?"点击下方按键  添加2~4个对应按键  添加组合键":"点击下方按键  添加对应按键  到主屏",16,false);title.setTextColor(0xFFD0D0D5);title.setGravity(Gravity.CENTER);top.addView(title,new LinearLayout.LayoutParams(0,-1,1));
        if(pickerCombo){TextView clear=button("清空",()->{chordSelection.clear();renderPicker();});top.addView(clear,ui.size(76,36));TextView save=button("保存",this::saveChordSelection);save.setBackground(ui.background(chordSelection.size()>=2?ACCENT:0xFF202024,5));save.setEnabled(chordSelection.size()>=2);LinearLayout.LayoutParams p=ui.size(76,36);p.leftMargin=ui.dp(16);top.addView(save,p);}shell.addView(top,new LinearLayout.LayoutParams(-1,screenPx(.102f,false)));
        FrameLayout preview=new FrameLayout(getContext());preview.setBackgroundColor(0xFF27272D);shell.addView(preview,new LinearLayout.LayoutParams(-1,screenPx(.222f,false)));
        if(pickerCombo){LinearLayout slots=ui.row();slots.setGravity(Gravity.CENTER);preview.addView(slots,new LayoutParams(-1,-1));for(int i=0;i<Math.max(2,chordSelection.size());i++){if(i>0){TextView plus=text("+",22,false);plus.setGravity(Gravity.CENTER);slots.addView(plus,ui.size(40,48));}final int index=i;String label=i<chordSelection.size()?stepName(chordSelection.get(i)):"请添加";TextView slot=button(label,()->{if(index<chordSelection.size()){chordSelection.remove(index);renderPicker();}});slot.setBackground(ui.outlined(0xFF414148,i==chordSelection.size()?0xFF7AA7FF:0xFF414148,8));slots.addView(slot,ui.size(70,48));}}
        LinearLayout tabs=ui.row();tabs.setPadding(screenPx(.055f,true),0,0,0);tabs.setBackgroundColor(0xFF1B1B21);String[] tabNames=pickerCombo?new String[]{"主键盘","鼠标按键"}:new String[]{"主键盘","鼠标按键与轮盘","功能键"};
        for(int i=0;i<tabNames.length;i++){final int index=i;LinearLayout cell=ui.column();TextView tab=button(tabNames[i],()->{pickerTab=index;renderPicker();});tab.setBackgroundColor(Color.TRANSPARENT);tab.setTextColor(i==pickerTab?0xFF79A7FF:0xFF9A9AA2);cell.addView(tab,new LinearLayout.LayoutParams(-1,0,1));View underline=new View(getContext());underline.setBackgroundColor(i==pickerTab?0xFF79A7FF:Color.TRANSPARENT);cell.addView(underline,new LinearLayout.LayoutParams(-1,ui.dp(2)));LinearLayout.LayoutParams tp=ui.size(i==1&&!pickerCombo?140:94,-1);tp.rightMargin=ui.dp(12);tabs.addView(cell,tp);}shell.addView(tabs,new LinearLayout.LayoutParams(-1,screenPx(.117f,false)));
        LinearLayout body=ui.column();body.setPadding(screenPx(.055f,true),screenPx(.024f,false),screenPx(.011f,true),screenPx(.024f,false));shell.addView(body,new LinearLayout.LayoutParams(-1,0,1));
        if(pickerTab==0)buildKeyboardPicker(body);else if(pickerTab==1)buildPointerPicker(body);else buildFunctionPicker(body);
    }
    private String stepName(RemoteKeyMappings.Step step){return "mouse".equals(step.kind)?(step.key==1?"左键":step.key==2?"右键":"中键"):mappingKeyName(step.key);}
    private void choosePicker(String kind,int code,String label){
        if(pickerCombo){RemoteKeyMappings.Step candidate=new RemoteKeyMappings.Step(kind,code,new int[0],0,0);for(RemoteKeyMappings.Step item:chordSelection)if(item.kind.equals(kind)&&item.key==code){toast("此按键已添加");return;}if(chordSelection.size()>=4){toast("组合键最多4个按键");return;}chordSelection.add(candidate);renderPicker();return;}
        addPickedEntry(kind,code,label,java.util.Collections.emptyList());
    }
    private void addPickedEntry(String kind,int code,String label,List<RemoteKeyMappings.Step> steps){
        RemoteKeyMappings.Entry old=pickerExisting;RemoteKeyMappings.Entry entry=new RemoteKeyMappings.Entry(old==null?"entry-"+UUID.randomUUID():old.id,old==null?label:old.name,kind,code,new int[0],old==null?.5f:old.x,old==null?.5f:old.y,steps);
        if(!entry.valid()){toast("该按键尚未接通");return;}if(old==null)draft.add(entry);else replaceDraft(entry);closePicker();renderEditorKeys();
    }
    private void saveChordSelection(){if(!RemoteKeyMappings.validChord(chordSelection)){toast("请选择2~4个不同按键");return;}if("windows".equals(platform)&&RemoteKeyMappings.chordIsSas(chordSelection)){toast("Ctrl+Alt+Delete请使用系统安全选项");return;}ArrayList<String> names=new ArrayList<>();for(RemoteKeyMappings.Step step:chordSelection)names.add(stepName(step));addPickedEntry("chord",0,String.join("+",names),new ArrayList<>(chordSelection));}
    private TextView pickerKey(String label,String kind,int code){TextView key=button(label,()->choosePicker(kind,code,label));key.setTextSize(14);key.setMinHeight(0);key.setPadding(ui.dp(2),0,ui.dp(2),0);key.setBackground(ui.background(0xFF30333B,4));if(!RemoteKeyMappings.validKey(code)&&"key".equals(kind)){key.setAlpha(.35f);key.setEnabled(false);}return key;}
    private void keyboardRow(LinearLayout parent,String[] labels,int[] codes,float[] weights){LinearLayout row=ui.row();for(int i=0;i<labels.length;i++){TextView key=pickerKey(labels[i],"key",codes[i]);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-1,weights==null?1:weights[i]);if(i>0)p.leftMargin=ui.dp(5);row.addView(key,p);}LinearLayout.LayoutParams rp=new LinearLayout.LayoutParams(-1,0,1);rp.bottomMargin=ui.dp(5);parent.addView(row,rp);}
    private void buildKeyboardPicker(LinearLayout body){
        LinearLayout area=ui.row();body.addView(area,new LinearLayout.LayoutParams(-1,-1));LinearLayout main=ui.column();area.addView(main,new LinearLayout.LayoutParams(0,-1,4));LinearLayout nav=ui.column();LinearLayout.LayoutParams np=new LinearLayout.LayoutParams(0,-1,1.05f);np.leftMargin=ui.dp(18);area.addView(nav,np);
        keyboardRow(main,new String[]{"Esc","F1","F2","F3","F4","F5","F6","F7","F8","F9","F10","F11","F12"},new int[]{27,112,113,114,115,116,117,118,119,120,121,122,123},null);
        keyboardRow(main,new String[]{"`","1","2","3","4","5","6","7","8","9","0","-","=","⌫"},new int[]{192,49,50,51,52,53,54,55,56,57,48,189,187,8},new float[]{1,1,1,1,1,1,1,1,1,1,1,1,1,1.8f});
        keyboardRow(main,new String[]{"Tab","Q","W","E","R","T","Y","U","I","O","P","[","]","\\"},new int[]{9,81,87,69,82,84,89,85,73,79,80,219,221,220},new float[]{1.5f,1,1,1,1,1,1,1,1,1,1,1,1,1.2f});
        keyboardRow(main,new String[]{"Caps","A","S","D","F","G","H","J","K","L",";","'","Enter"},new int[]{20,65,83,68,70,71,72,74,75,76,186,222,13},new float[]{1.7f,1,1,1,1,1,1,1,1,1,1,1,1.8f});
        keyboardRow(main,new String[]{"Shift","Z","X","C","V","B","N","M",",",".","/","Shift"},new int[]{16,90,88,67,86,66,78,77,188,190,191,16},new float[]{2,1,1,1,1,1,1,1,1,1,1,2});
        keyboardRow(main,new String[]{"Ctrl","Win","Alt","Space","Alt","Win","Menu","Ctrl"},new int[]{17,91,18,32,18,91,93,17},new float[]{1,1,1,6,1,1,1,1});
        LinearLayout mode=ui.row();for(int i=0;i<2;i++){final boolean numeric=i==1;TextView toggle=button(i==0?"控制键":"数字键",()->{pickerNumpad=numeric;renderPicker();});toggle.setMinHeight(0);toggle.setBackground(ui.background(pickerNumpad==numeric?ACCENT:0xFF33353B,3));LinearLayout.LayoutParams tp=new LinearLayout.LayoutParams(0,-1,1);mode.addView(toggle,tp);}LinearLayout.LayoutParams mp=new LinearLayout.LayoutParams(-1,0,1);mp.bottomMargin=ui.dp(5);nav.addView(mode,mp);
        if(pickerNumpad){keyboardRow(nav,new String[]{"7","8","9"},new int[]{103,104,105},null);keyboardRow(nav,new String[]{"4","5","6"},new int[]{100,101,102},null);keyboardRow(nav,new String[]{"1","2","3"},new int[]{97,98,99},null);keyboardRow(nav,new String[]{"0",".","Enter"},new int[]{96,110,13},null);keyboardRow(nav,new String[]{"+","-","/"},new int[]{107,109,111},null);}
        else{keyboardRow(nav,new String[]{"Prtsc","Scroll","Pause"},new int[]{44,145,19},null);keyboardRow(nav,new String[]{"Ins","Home","Page\nUp"},new int[]{45,36,33},null);keyboardRow(nav,new String[]{"Delete","End","Page\nDown"},new int[]{46,35,34},null);keyboardRow(nav,new String[]{"↑"},new int[]{38},null);keyboardRow(nav,new String[]{"←","↓","→"},new int[]{37,40,39},null);}
    }
    private void buildPointerPicker(LinearLayout body){
        LinearLayout row=ui.row();body.addView(row,new LinearLayout.LayoutParams(-1,-1));
        if(!pickerCombo){for(String kind:new String[]{"joystick_wasd","joystick_arrows"}){final String type=kind;TextView stick=button(kind.endsWith("wasd")?"W\nA       ●       D\nS":"↑\n←       ●       →\n↓",()->choosePicker(type,0,type.endsWith("wasd")?"WASD":"方向键"));stick.setTextSize(25);stick.setBackground(ui.background(0xFF27272D,5));LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-1,2);p.rightMargin=ui.dp(10);row.addView(stick,p);}}
        LinearLayout small=ui.column();row.addView(small,new LinearLayout.LayoutParams(0,-1,pickerCombo?5:4));
        LinearLayout top=ui.row();small.addView(top,new LinearLayout.LayoutParams(-1,0,1));String[] labels={"左键","右键","中键","上侧键","下侧键"};for(int i=0;i<labels.length;i++){final int code=i+1;TextView tile=button("◉\n\n"+labels[i],()->choosePicker("mouse",code,labels[code-1]));tile.setBackground(ui.background(0xFF27272D,5));if(i>2){tile.setAlpha(.4f);tile.setOnClickListener(v->toast("鼠标侧键协议尚未接通"));}LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-1,1);p.rightMargin=ui.dp(10);top.addView(tile,p);}
        if(!pickerCombo){LinearLayout wheels=ui.row();LinearLayout.LayoutParams wp=new LinearLayout.LayoutParams(-1,0,1);wp.topMargin=ui.dp(10);small.addView(wheels,wp);for(int direction:new int[]{1,-1}){TextView tile=button(direction>0?"▲\n▲\n上滚轮":"▼\n▼\n下滚轮",()->choosePicker("scroll",direction,direction>0?"上滚轮":"下滚轮"));tile.setBackground(ui.background(0xFF27272D,5));LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-1,1);p.rightMargin=ui.dp(10);wheels.addView(tile,p);}}}
    private void buildFunctionPicker(LinearLayout body){LinearLayout row=ui.row();body.addView(row,new LinearLayout.LayoutParams(-1,-1));for(String title:new String[]{"宏按键","键盘输入","轮盘功能夹","列表功能夹"}){TextView tile=button(title,()->{if(title.equals("宏按键")){closePicker();editMacro(null);}else toast("此功能控件尚未接通，未加入方案");});tile.setBackground(ui.background(0xFF27272D,5));LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-1,1);p.rightMargin=ui.dp(10);row.addView(tile,p);}}
    private void setViewOption(String key,boolean value){appearance.edit().putBoolean(key,value).apply();actions.sessionOption(key,value);}
    private void setViewValue(String key,float value){appearance.edit().putFloat(key,value).apply();actions.sessionValue(key,value);}
    private void openViewSettings(){
        cancelInput();closePicker();pickerLayer=new FrameLayout(getContext());pickerLayer.setClickable(true);pickerLayer.setBackgroundColor(0xFF27272D);addView(pickerLayer,new LayoutParams(-1,-1));
        LinearLayout shell=ui.column();pickerLayer.addView(shell,new LayoutParams(-1,-1));LinearLayout header=ui.row();header.setPadding(screenPx(.055f,true),0,screenPx(.055f,true),0);header.setBackgroundColor(0xFF101012);header.addView(button("‹",this::closePicker),ui.size(44,-1));TextView title=text("视角控制",16,true);title.setGravity(Gravity.CENTER);header.addView(title,new LinearLayout.LayoutParams(0,-1,1));header.addView(new View(getContext()),ui.size(44,1));shell.addView(header,new LinearLayout.LayoutParams(-1,screenPx(.112f,false)));
        ScrollView scroll=new ScrollView(getContext());LinearLayout content=ui.column();content.setPadding(screenPx(.055f,true),screenPx(.039f,false),screenPx(.055f,true),screenPx(.03f,false));scroll.addView(content);shell.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout enabled=viewCard(content);viewToggle(enabled,"开启3D视角控制","view3dEnabled",false,true,"");section(content,"基础设置");LinearLayout basic=viewCard(content);
        String[] modes={"跟随鼠标移动","左键按住拖拽","右键按住拖拽","中键按住拖拽"};SegmentedControl mode=new SegmentedControl(ui,modes,(int)optionFloat("view3dMode",0,0,3),true,index->setViewValue("view3dMode",index));mode.remoteTrack(ui);basic.addView(mode,ui.size(-1,52));
        LinearLayout region=ui.row();region.setPadding(ui.dp(14),ui.dp(8),ui.dp(14),ui.dp(8));TextView regionLabel=text("控制区域",15,false);region.addView(regionLabel,new LinearLayout.LayoutParams(0,ui.dp(46),1));SegmentedControl regionChoice=new SegmentedControl(ui,new String[]{"全屏","右半屏"},appearance.getBoolean("view3dRightHalf",false)?1:0,true,index->setViewOption("view3dRightHalf",index==1));regionChoice.remoteTrack(ui);region.addView(regionChoice,new LinearLayout.LayoutParams(0,ui.dp(46),1));basic.addView(region);viewSlider(basic,"X轴灵敏度","view3dSensitivityX");viewSlider(basic,"Y轴灵敏度","view3dSensitivityY");
        section(content,"按键隐藏");LinearLayout hidden=viewCard(content);viewToggle(hidden,"自动隐藏虚拟按键","view3dAutoHide",false,false,"等待被控端鼠标锁定反馈；当前不会自动判断游戏锁定状态。");LinearLayout auto=viewRow(hidden,"自动隐藏按键设置");TextView unavailable=text("暂不可用  ›",12,false);unavailable.setTextColor(MUTED);auto.addView(unavailable);auto.setAlpha(.5f);
        section(content,"其他设置");LinearLayout other=viewCard(content);viewToggle(other,"禁用游戏画面点击","view3dDisableClicks",true,true,"启用3D视角时禁用画面点击；映射按键仍可使用。");
    }
    private void section(LinearLayout content,String title){TextView label=text(title,13,false);label.setTextColor(0xFF9C9CA3);label.setPadding(0,ui.dp(18),0,ui.dp(8));content.addView(label);}
    private LinearLayout viewCard(LinearLayout content){LinearLayout card=ui.column();card.setBackground(ui.background(0xFF59595F,9));content.addView(card,new LinearLayout.LayoutParams(-1,-2));return card;}
    private LinearLayout viewRow(LinearLayout card,String title){LinearLayout row=ui.row();row.setPadding(ui.dp(14),ui.dp(10),ui.dp(14),ui.dp(10));row.setMinimumHeight(ui.dp(57));TextView label=text(title,15,false);label.setGravity(Gravity.CENTER_VERTICAL);row.addView(label,new LinearLayout.LayoutParams(0,-1,1));card.addView(row);return row;}
    private void viewToggle(LinearLayout card,String title,String key,boolean fallback,boolean supported,String hint){LinearLayout row=viewRow(card,title);Switch toggle=new Switch(getContext());toggle.setChecked(appearance.getBoolean(key,fallback));toggle.setEnabled(supported);toggle.setThumbTintList(ColorStateList.valueOf(Color.WHITE));toggle.setTrackTintList(new ColorStateList(new int[][]{new int[]{android.R.attr.state_checked},new int[]{}},new int[]{ACCENT,0xFF3A3B42}));row.addView(toggle,ui.size(48,36));if(supported)toggle.setOnCheckedChangeListener((v,checked)->setViewOption(key,checked));else row.setAlpha(.6f);if(!hint.isEmpty()){TextView note=text(hint,11,false);note.setTextColor(MUTED);note.setPadding(ui.dp(16),0,ui.dp(16),ui.dp(12));card.addView(note);}}
    private void viewSlider(LinearLayout card,String title,String key){LinearLayout row=viewRow(card,title);row.getChildAt(0).setLayoutParams(new LinearLayout.LayoutParams(ui.dp(144),-1));android.widget.SeekBar slider=new android.widget.SeekBar(getContext());slider.setMax(110);slider.setProgress(Math.round((optionFloat(key,1,.25f,3)-.25f)*40));slider.setProgressTintList(ColorStateList.valueOf(ACCENT));slider.setThumbTintList(ColorStateList.valueOf(Color.WHITE));slider.setContentDescription(title);row.addView(slider,new LinearLayout.LayoutParams(0,ui.dp(38),1));slider.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener(){public void onProgressChanged(android.widget.SeekBar bar,int value,boolean user){if(user)setViewValue(key,.25f+value/40f);}public void onStartTrackingTouch(android.widget.SeekBar bar){}public void onStopTrackingTouch(android.widget.SeekBar bar){}});}
    private void editEntry(RemoteKeyMappings.Entry existing,boolean combo){
        if(existing==null&&draft.size()>=RemoteKeyMappings.MAX_ENTRIES){toast(L10n.tr("每个方案最多保存 32 个按键"));return;}
        EditText name=new EditText(getContext());name.setSingleLine();name.setHint(L10n.tr("按键名称（可选）"));name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(64)});if(existing!=null)name.setText(existing.name);
        List<Integer> keys=RemoteShortcuts.keys();String[] labels=new String[keys.size()];int selected=0;for(int i=0;i<keys.size();i++){labels[i]=RemoteShortcuts.keyName(keys.get(i),platform);if(existing!=null&&keys.get(i)==existing.key)selected=i;}
        Spinner main=new Spinner(getContext());main.setAdapter(new ArrayAdapter<>(getContext(),android.R.layout.simple_spinner_dropdown_item,labels));main.setSelection(selected);
        ArrayList<Integer> chosen=new ArrayList<>();if(existing!=null)for(int value:existing.modifiers)chosen.add(value);else if(combo)chosen.add(17);
        LinearLayout content=ui.column();content.setPadding(ui.dp(16),0,ui.dp(16),ui.dp(8));content.addView(name,ui.size(-1,48));content.addView(main,ui.size(-1,48));
        if(combo){LinearLayout modifiers=ui.row();for(int value:RemoteKeyMappings.MODIFIERS){CheckBox box=new CheckBox(getContext());box.setText(RemoteShortcuts.modifierName(value,platform));box.setTextSize(12);box.setChecked(chosen.contains(value));box.setOnCheckedChangeListener((v,checked)->{if(checked&&!chosen.contains(value))chosen.add(value);else if(!checked)chosen.remove(Integer.valueOf(value));});modifiers.addView(box,new LinearLayout.LayoutParams(0,ui.dp(48),1));}content.addView(modifiers);}
        AlertDialog.Builder builder=new AlertDialog.Builder(getContext()).setTitle(L10n.tr(existing!=null?"编辑按键":combo?"添加组合键":"添加单个按键")).setView(content).setNegativeButton(L10n.tr("取消"),null).setPositiveButton(L10n.tr("确定"),null);
        if(existing!=null)builder.setNeutralButton(L10n.tr("删除"),(d,w)->{draft.removeIf(item->item.id.equals(existing.id));renderEditorKeys();});
        dismissLocalDialog();localDialog=builder.create();
        localDialog.setOnShowListener(d->localDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            int key=keys.get(main.getSelectedItemPosition());int[] mods=chosen.stream().mapToInt(Integer::intValue).toArray();String title=name.getText().toString().trim();
            RemoteKeyMappings.Entry entry=new RemoteKeyMappings.Entry(existing==null?"entry-"+UUID.randomUUID():existing.id,title.isEmpty()?RemoteShortcuts.keyName(key,platform):title,key,mods,existing==null?.5f:existing.x,existing==null?.5f:existing.y);
            if(existing==null)draft.add(entry);else replaceDraft(entry);dismissLocalDialog();renderEditorKeys();
        }));localDialog.show();
    }
    private void editPointerEntry(RemoteKeyMappings.Entry existing){
        if(existing==null&&draft.size()>=RemoteKeyMappings.MAX_ENTRIES){toast(L10n.tr("每个方案最多保存 32 个按键"));return;}
        String[] labels={L10n.tr("鼠标左键"),L10n.tr("鼠标右键"),L10n.tr("鼠标中键"),L10n.tr("上滚轮"),L10n.tr("下滚轮"),L10n.tr("WASD 轮盘"),L10n.tr("方向键轮盘")};
        String[] kinds={"mouse","mouse","mouse","scroll","scroll","joystick_wasd","joystick_arrows"};int[] values={1,2,3,1,-1,0,0};
        LinearLayout content=ui.column();content.setPadding(ui.dp(16),0,ui.dp(16),ui.dp(8));
        EditText name=new EditText(getContext());name.setSingleLine();name.setHint(L10n.tr("按键名称（可选）"));name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(64)});if(existing!=null)name.setText(existing.name);content.addView(name,ui.size(-1,48));
        Spinner choice=new Spinner(getContext());choice.setAdapter(new ArrayAdapter<>(getContext(),android.R.layout.simple_spinner_dropdown_item,labels));for(int i=0;i<kinds.length;i++)if(existing!=null&&existing.kind.equals(kinds[i])&&existing.key==values[i])choice.setSelection(i);content.addView(choice,ui.size(-1,48));
        TextView hint=text(L10n.tr("鼠标键按住保持；滚轮长按连续滚动；轮盘支持斜向同时按住两个方向。"),12,false);hint.setTextColor(MUTED);content.addView(hint);
        AlertDialog.Builder builder=new AlertDialog.Builder(getContext()).setTitle(L10n.tr(existing==null?"添加鼠标与轮盘":"编辑鼠标与轮盘")).setView(content).setNegativeButton(L10n.tr("取消"),null).setPositiveButton(L10n.tr("确定"),null);
        if(existing!=null)builder.setNeutralButton(L10n.tr("删除"),(d,w)->{draft.removeIf(item->item.id.equals(existing.id));renderEditorKeys();});
        dismissLocalDialog();localDialog=builder.create();localDialog.setOnShowListener(d->localDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            int index=choice.getSelectedItemPosition();String title=name.getText().toString().trim();
            RemoteKeyMappings.Entry entry=new RemoteKeyMappings.Entry(existing==null?"entry-"+UUID.randomUUID():existing.id,title.isEmpty()?labels[index]:title,kinds[index],values[index],new int[0],existing==null?.5f:existing.x,existing==null?.5f:existing.y);
            if(existing==null)draft.add(entry);else replaceDraft(entry);dismissLocalDialog();renderEditorKeys();
        }));localDialog.show();
    }
    private EditText jsonEditor(String value){
        EditText input=new EditText(getContext());input.setText(value);input.setTextSize(12);input.setTypeface(android.graphics.Typeface.MONOSPACE);input.setGravity(Gravity.TOP);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(RemoteKeyMappings.MAX_JSON_CHARS)});input.setMinLines(5);input.setMaxLines(12);return input;
    }
    private void importScheme(){
        dismissLocalDialog();EditText input=jsonEditor("");input.setHint(L10n.tr("粘贴操控方案 JSON（仅按键公开内容）"));
        localDialog=new AlertDialog.Builder(getContext()).setTitle(L10n.tr("导入操控方案")).setView(input).setNegativeButton(L10n.tr("取消"),null).setPositiveButton(L10n.tr("导入"),null).create();
        localDialog.setOnShowListener(d->localDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{String error=store.importProfile(platform,input.getText().toString());if(!error.isEmpty()){input.setError(error);return;}dismissLocalDialog();openMappingPage(false);}));localDialog.show();
    }
    private void exportScheme(RemoteKeyMappings.Profile profile){
        dismissLocalDialog();String json=store.exportProfile(platform,profile);EditText content=jsonEditor(json);content.setKeyListener(null);content.setTextIsSelectable(true);
        localDialog=new AlertDialog.Builder(getContext()).setTitle(L10n.tr("导出操控方案")).setMessage(L10n.tr("仅包含方案名称、按键和布局，不包含账号或连接凭据。")).setView(content).setNegativeButton(L10n.tr("关闭"),null).setPositiveButton(L10n.tr("复制 JSON"),(d,w)->{
            android.content.ClipboardManager clipboard=(android.content.ClipboardManager)getContext().getSystemService(Context.CLIPBOARD_SERVICE);clipboard.setPrimaryClip(android.content.ClipData.newPlainText("CrossDesk key mapping",json));toast(L10n.tr("已复制方案 JSON"));}).show();
    }
    private void editMacro(RemoteKeyMappings.Entry existing){
        if(existing==null&&draft.size()>=RemoteKeyMappings.MAX_ENTRIES){toast(L10n.tr("每个方案最多保存 32 个按键"));return;}
        // Work on a private list. Neither row actions nor nested dialogs touch the
        // mapping draft until the primary editor's Confirm button is pressed.
        ArrayList<RemoteKeyMappings.Step> steps=new ArrayList<>();
        if(existing!=null)steps.addAll(existing.steps);
        else steps.add(new RemoteKeyMappings.Step("key",65,new int[0],80,100));
        LinearLayout content=ui.column();content.setPadding(ui.dp(16),0,ui.dp(16),ui.dp(12));content.setBackgroundColor(PANEL);
        EditText name=new EditText(getContext());name.setTextColor(TEXT);name.setHintTextColor(MUTED);name.setSingleLine();name.setHint(L10n.tr("宏名称"));name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(64)});name.setText(existing==null?L10n.tr("宏按键"):existing.name);content.addView(name,ui.size(-1,48));
        TextView help=text(L10n.tr("最多 16 步；每步按住/间隔 0–2000 毫秒，总时长最多 30 秒。再次点击运行中的宏可停止。"),12,false);help.setTextColor(MUTED);content.addView(help);ui.gap(content,8);
        TextView summary=text("",12,false);content.addView(summary);ui.gap(content,6);
        LinearLayout rows=ui.column();content.addView(rows,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout tools=ui.row();TextView add=button("＋ "+L10n.tr("添加步骤"),()->{});tools.addView(add,new LinearLayout.LayoutParams(0,ui.dp(44),1));
        TextView advanced=button(L10n.tr("高级 JSON"),()->{});tools.addView(advanced,new LinearLayout.LayoutParams(0,ui.dp(44),1));content.addView(tools);
        ScrollView scroll=new ScrollView(getContext());scroll.addView(content);
        AlertDialog.Builder builder=new AlertDialog.Builder(new android.view.ContextThemeWrapper(getContext(),android.R.style.Theme_Material_Dialog_Alert)).setTitle(L10n.tr(existing==null?"添加宏按键":"编辑宏按键")).setView(scroll).setNegativeButton(L10n.tr("取消"),null).setPositiveButton(L10n.tr("确定"),null);
        if(existing!=null)builder.setNeutralButton(L10n.tr("删除"),(d,w)->{draft.removeIf(item->item.id.equals(existing.id));renderEditorKeys();});
        dismissLocalDialog();final AlertDialog editor=builder.create();localDialog=editor;
        Runnable render=()->renderMacroSteps(editor,steps,rows,summary,add);
        add.setOnClickListener(v->{if(steps.size()<RemoteKeyMappings.MAX_MACRO_STEPS)editMacroStep(editor,steps,-1,render);});
        advanced.setOnClickListener(v->editMacroJson(editor,steps,render));
        editor.setOnDismissListener(d->{dismissMacroChildren();if(localDialog==editor)localDialog=null;});
        editor.setOnShowListener(d->{
            render.run();editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                String title=name.getText().toString().trim();if(title.isEmpty()){name.setError(L10n.tr("请输入名称"));return;}
                if(!RemoteKeyMappings.validSteps(steps)){summary.setText(L10n.tr("请保留 1–16 个有效步骤，总时长不能超过 30 秒。"));summary.setTextColor(0xFFFF8E8E);return;}
                RemoteKeyMappings.Entry entry=new RemoteKeyMappings.Entry(existing==null?"entry-"+UUID.randomUUID():existing.id,title,RemoteKeyMappings.Entry.MACRO,0,new int[0],existing==null?.5f:existing.x,existing==null?.5f:existing.y,steps);
                if(existing==null)draft.add(entry);else replaceDraft(entry);dismissLocalDialog();renderEditorKeys();
            });
        });editor.show();
    }
    private void renderMacroSteps(AlertDialog editor,ArrayList<RemoteKeyMappings.Step> steps,LinearLayout rows,TextView summary,TextView add){
        rows.removeAllViews();int duration=0;for(RemoteKeyMappings.Step step:steps)duration+=step.holdMs+step.delayMs;
        summary.setText(steps.size()+" / "+RemoteKeyMappings.MAX_MACRO_STEPS+L10n.tr(" 步")+"  ·  "+duration+" / "+RemoteKeyMappings.MAX_MACRO_MS+" ms");
        summary.setTextColor(RemoteKeyMappings.validSteps(steps)?MUTED:0xFFFF8E8E);add.setEnabled(steps.size()<RemoteKeyMappings.MAX_MACRO_STEPS);add.setAlpha(add.isEnabled()?1f:.4f);
        if(steps.isEmpty()){TextView empty=text(L10n.tr("还没有步骤，点击下方添加。"),13,false);empty.setTextColor(MUTED);empty.setPadding(0,ui.dp(12),0,ui.dp(12));rows.addView(empty);}
        for(int i=0;i<steps.size();i++){
            final int index=i;RemoteKeyMappings.Step step=steps.get(i);LinearLayout block=ui.column();block.setPadding(ui.dp(12),ui.dp(8),ui.dp(8),ui.dp(6));block.setBackground(ui.background(0xFF353841,10));
            TextView label=text((i+1)+". "+macroStepLabel(step),14,false);label.setMaxLines(2);block.addView(label);ui.gap(block,4);
            TextView time=text(("delay".equals(step.kind)?L10n.tr("等待 "):L10n.tr("按住 "))+step.holdMs+" ms  ·  "+L10n.tr("间隔 ")+step.delayMs+" ms",11,false);
            if("delay".equals(step.kind))time.setText(L10n.tr("等待 ")+step.delayMs+" ms");time.setTextColor(MUTED);block.addView(time);
            LinearLayout actions=ui.row();TextView edit=button(L10n.tr("编辑"),()->editMacroStep(editor,steps,index,()->renderMacroSteps(editor,steps,rows,summary,add)));actions.addView(edit,new LinearLayout.LayoutParams(0,ui.dp(44),1));
            TextView up=button("↑",()->{java.util.Collections.swap(steps,index,index-1);renderMacroSteps(editor,steps,rows,summary,add);});up.setContentDescription(L10n.tr("上移步骤")+" "+(i+1));up.setEnabled(i>0);up.setAlpha(i>0?1f:.3f);actions.addView(up,ui.size(44,44));
            TextView down=button("↓",()->{java.util.Collections.swap(steps,index,index+1);renderMacroSteps(editor,steps,rows,summary,add);});down.setContentDescription(L10n.tr("下移步骤")+" "+(i+1));down.setEnabled(i<steps.size()-1);down.setAlpha(i<steps.size()-1?1f:.3f);actions.addView(down,ui.size(44,44));
            TextView remove=button("×",()->{steps.remove(index);renderMacroSteps(editor,steps,rows,summary,add);});remove.setTextColor(0xFFFF8E8E);remove.setContentDescription(L10n.tr("删除步骤")+" "+(i+1));actions.addView(remove,ui.size(44,44));block.addView(actions);rows.addView(block);ui.gap(rows,8);
        }
    }
    private String macroStepLabel(RemoteKeyMappings.Step step){
        if("mouse".equals(step.kind))return L10n.tr(step.key==1?"鼠标左键":step.key==2?"鼠标右键":"鼠标中键");
        if("scroll".equals(step.kind))return L10n.tr(step.key>0?"向上滚动":"向下滚动");
        if("delay".equals(step.kind))return L10n.tr("等待");
        ArrayList<String> keys=new ArrayList<>();for(int modifier:step.modifiers)keys.add(RemoteShortcuts.modifierName(modifier,platform));keys.add(RemoteShortcuts.keyName(step.key,platform));return L10n.tr("键盘：")+String.join(" + ",keys);
    }
    private Spinner macroSpinner(String[] labels,int selected){
        Spinner spinner=new Spinner(getContext());spinner.setAdapter(new ArrayAdapter<String>(getContext(),android.R.layout.simple_spinner_dropdown_item,labels){
            @Override public View getView(int position,View reuse,android.view.ViewGroup parent){TextView label=(TextView)super.getView(position,reuse,parent);label.setTextColor(TEXT);label.setBackgroundColor(PANEL);return label;}
            @Override public View getDropDownView(int position,View reuse,android.view.ViewGroup parent){TextView label=(TextView)super.getDropDownView(position,reuse,parent);label.setTextColor(TEXT);label.setBackgroundColor(TILE);label.setMinHeight(ui.dp(44));return label;}
        });spinner.setContentDescription(L10n.tr("选择步骤参数"));int initial=Math.max(0,Math.min(labels.length-1,selected));spinner.setTag(initial);spinner.setSelection(initial);return spinner;
    }
    private int macroSelection(Spinner spinner){
        int selected=spinner.getSelectedItemPosition();
        if(selected<0)selected=spinner.getTag() instanceof Integer?(Integer)spinner.getTag():0;
        return Math.max(0,Math.min(Math.max(0,spinner.getCount()-1),selected));
    }
    private EditText macroMilliseconds(int value){
        EditText input=new EditText(getContext());input.setTextColor(TEXT);input.setHintTextColor(MUTED);input.setSingleLine();input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4)});input.setText(Integer.toString(value));input.setSelectAllOnFocus(true);return input;
    }
    private int macroMilliseconds(EditText input){
        try{int value=Integer.parseInt(input.getText().toString());if(value>=0&&value<=RemoteKeyMappings.MAX_STEP_MS)return value;}catch(NumberFormatException ignored){}
        input.setError(L10n.tr("请输入 0–2000 毫秒"));return -1;
    }
    private void macroField(LinearLayout parent,String label,View input){
        TextView title=text(L10n.tr(label),13,false);title.setTextColor(MUTED);parent.addView(title);input.setContentDescription(L10n.tr(label));parent.addView(input,ui.size(-1,48));
    }
    private void editMacroStep(AlertDialog editor,ArrayList<RemoteKeyMappings.Step> steps,int index,Runnable render){
        if(!editor.isShowing()||index<0&&steps.size()>=RemoteKeyMappings.MAX_MACRO_STEPS)return;
        RemoteKeyMappings.Step old=index>=0?steps.get(index):new RemoteKeyMappings.Step("key",65,new int[0],80,100);
        String[] kinds={"key","mouse","scroll","delay"},typeLabels={L10n.tr("键盘按键"),L10n.tr("鼠标按键"),L10n.tr("滚轮"),L10n.tr("等待")};int selected=0;for(int i=0;i<kinds.length;i++)if(kinds[i].equals(old.kind))selected=i;
        LinearLayout form=ui.column();form.setPadding(ui.dp(16),ui.dp(4),ui.dp(16),ui.dp(12));form.setBackgroundColor(PANEL);Spinner type=macroSpinner(typeLabels,selected);type.setContentDescription(L10n.tr("步骤类型"));macroField(form,"步骤类型",type);
        List<Integer> keys=RemoteShortcuts.keys();String[] keyNames=new String[keys.size()];int keySelection=0;for(int i=0;i<keys.size();i++){keyNames[i]=RemoteShortcuts.keyName(keys.get(i),platform);if(keys.get(i)==old.key)keySelection=i;}
        Spinner key=macroSpinner(keyNames,keySelection),mouse=macroSpinner(new String[]{L10n.tr("左键"),L10n.tr("右键"),L10n.tr("中键")},"mouse".equals(old.kind)?old.key-1:0),wheel=macroSpinner(new String[]{L10n.tr("向上滚动"),L10n.tr("向下滚动")},"scroll".equals(old.kind)&&old.key<0?1:0);
        LinearLayout keyFields=ui.column();macroField(keyFields,"按键",key);LinearLayout modifiers=ui.row();ArrayList<Integer> chosen=new ArrayList<>();for(int value:old.modifiers)chosen.add(value);
        for(int value:RemoteKeyMappings.MODIFIERS){CheckBox box=new CheckBox(getContext());box.setText(RemoteShortcuts.modifierName(value,platform));box.setTextColor(TEXT);box.setTextSize(12);box.setChecked(chosen.contains(value));box.setOnCheckedChangeListener((v,checked)->{if(checked&&!chosen.contains(value))chosen.add(value);else if(!checked)chosen.remove(Integer.valueOf(value));});modifiers.addView(box,new LinearLayout.LayoutParams(0,ui.dp(44),1));}keyFields.addView(modifiers);form.addView(keyFields);
        LinearLayout mouseFields=ui.column();macroField(mouseFields,"按键",mouse);form.addView(mouseFields);LinearLayout wheelFields=ui.column();macroField(wheelFields,"方向",wheel);form.addView(wheelFields);
        EditText hold=macroMilliseconds(old.holdMs),delay=macroMilliseconds(old.delayMs);LinearLayout holdFields=ui.column();macroField(holdFields,"按住时间（毫秒）",hold);form.addView(holdFields);TextView delayTitle=text("",13,false);delayTitle.setTextColor(MUTED);form.addView(delayTitle);form.addView(delay,ui.size(-1,48));
        TextView error=text("",12,false);error.setTextColor(0xFFFF8E8E);form.addView(error);
        Runnable update=()->{int position=macroSelection(type);keyFields.setVisibility(position==0?VISIBLE:GONE);mouseFields.setVisibility(position==1?VISIBLE:GONE);wheelFields.setVisibility(position==2?VISIBLE:GONE);holdFields.setVisibility(position<2?VISIBLE:GONE);delayTitle.setText(L10n.tr(position==3?"等待时间（毫秒）":"执行后间隔（毫秒）"));};
        type.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){public void onItemSelected(android.widget.AdapterView<?> parent,View view,int position,long id){update.run();}public void onNothingSelected(android.widget.AdapterView<?> parent){}});update.run();
        ScrollView scroll=new ScrollView(getContext());scroll.addView(form);AlertDialog child=new AlertDialog.Builder(new android.view.ContextThemeWrapper(getContext(),android.R.style.Theme_Material_Dialog_Alert)).setTitle(L10n.tr(index<0?"添加步骤":"编辑步骤")).setView(scroll).setNegativeButton(L10n.tr("取消"),null).setPositiveButton(L10n.tr("应用"),null).create();
        child.setOnShowListener(d->child.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            int position=macroSelection(type),holdMs=position<2?macroMilliseconds(hold):0,delayMs=macroMilliseconds(delay);if(holdMs<0||delayMs<0)return;
            int code=position==0?keys.get(macroSelection(key)):position==1?macroSelection(mouse)+1:position==2?(macroSelection(wheel)==0?1:-1):0;
            int[] mods=position==0?chosen.stream().mapToInt(Integer::intValue).toArray():new int[0];
            if("windows".equals(platform)&&position==0&&code==46&&chosen.contains(17)&&chosen.contains(18)){error.setText(L10n.tr("请使用系统安全选项发送 Ctrl+Alt+Delete"));return;}
            RemoteKeyMappings.Step candidate=new RemoteKeyMappings.Step(kinds[position],code,mods,holdMs,delayMs);ArrayList<RemoteKeyMappings.Step> proposed=new ArrayList<>(steps);if(index<0)proposed.add(candidate);else proposed.set(index,candidate);
            if(!RemoteKeyMappings.validSteps(proposed)){error.setText(L10n.tr("步骤无效，或宏总时长超过 30 秒。"));return;}
            if(!editor.isShowing())return;if(index<0)steps.add(candidate);else steps.set(index,candidate);child.dismiss();render.run();
        }));showMacroChild(editor,child);
    }
    private void editMacroJson(AlertDialog editor,ArrayList<RemoteKeyMappings.Step> steps,Runnable render){
        if(!editor.isShowing())return;String json="[]";try{json=RemoteKeyMappings.stepsJson(steps).toString(2);}catch(Exception ignored){}
        EditText input=jsonEditor(json);LinearLayout content=ui.column();content.setPadding(ui.dp(16),0,ui.dp(16),ui.dp(12));TextView help=text(L10n.tr("高级步骤 JSON。只有应用后才会替换当前列表；取消不会修改。"),12,false);help.setTextColor(MUTED);content.addView(help);content.addView(input);
        AlertDialog child=new AlertDialog.Builder(new android.view.ContextThemeWrapper(getContext(),android.R.style.Theme_Material_Dialog_Alert)).setTitle(L10n.tr("高级步骤 JSON")).setView(content).setNegativeButton(L10n.tr("取消"),null).setNeutralButton(L10n.tr("复制 JSON"),null).setPositiveButton(L10n.tr("应用"),null).create();
        child.setOnShowListener(d->{child.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{android.content.ClipboardManager clipboard=(android.content.ClipboardManager)getContext().getSystemService(Context.CLIPBOARD_SERVICE);clipboard.setPrimaryClip(android.content.ClipData.newPlainText("CrossDesk macro steps",input.getText().toString()));toast(L10n.tr("已复制步骤 JSON"));});
            child.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{try{List<RemoteKeyMappings.Step> parsed=RemoteKeyMappings.parseSteps(new org.json.JSONArray(input.getText().toString()));if("windows".equals(platform))for(RemoteKeyMappings.Step step:parsed)if(step.key==46&&java.util.Arrays.stream(step.modifiers).anyMatch(m->m==17)&&java.util.Arrays.stream(step.modifiers).anyMatch(m->m==18))throw new IllegalArgumentException("SAS");if(!editor.isShowing())return;steps.clear();steps.addAll(parsed);child.dismiss();render.run();}catch(Exception invalid){input.setError(L10n.tr("宏步骤 JSON 无效或超出限制"));}});
        });showMacroChild(editor,child);
    }
    private void showMacroChild(AlertDialog editor,AlertDialog child){
        if(!editor.isShowing())return;macroChildDialogs.add(child);child.setOnDismissListener(d->{if(!dismissingMacroChildren)macroChildDialogs.remove(child);});child.show();
    }
    private void dismissMacroChildren(){
        if(dismissingMacroChildren)return;dismissingMacroChildren=true;
        try{ArrayList<AlertDialog> children=new ArrayList<>(macroChildDialogs);macroChildDialogs.clear();for(int i=children.size()-1;i>=0;i--)children.get(i).dismiss();}finally{dismissingMacroChildren=false;}
    }
    private void dismissLocalDialog(){dismissMacroChildren();if(localDialog!=null){AlertDialog dialog=localDialog;localDialog=null;dialog.dismiss();}}
    private TextView text(String title,int size,boolean bold){TextView view=ui.text(title,size,bold);view.setTextColor(TEXT);return view;}
    private TextView button(String title,Runnable action){TextView button=ui.action(title,TEXT,action);button.setTextSize(14);button.setMinHeight(ui.dp(44));return button;}
    private void toast(String value){android.widget.Toast.makeText(getContext(),value,android.widget.Toast.LENGTH_SHORT).show();}
    private static float clamp(float value,float min,float max){return Math.max(min,Math.min(Math.max(min,max),value));}
}
