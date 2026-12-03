package cn.crossdesk.mobile;

import android.content.Context;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;

/** Reference-style terminal: black full-bleed transcript + bottom rounded key bar. */
final class TerminalView extends FrameLayout {
    private final TerminalSession terminal;
    private final MobileUi ui;
    private final TextView status,output;
    private EditText input;
    private final ScrollView scroll;
    private String rendered="";
    private final Runnable renderListener=this::render;

    TerminalView(Context context,TerminalSession terminal,Runnable disconnect){
        super(context);this.terminal=terminal;ui=new MobileUi(context);
        setBackgroundColor(0xFF000000);
        // Top status line: "PS C:\Users\sdgfc>" style prompt is part of the transcript.
        scroll=new ScrollView(context);scroll.setBackgroundColor(0xFF000000);scroll.setFillViewport(true);
        output=label("",14);output.setTextColor(0xFFF2F2F2);output.setTypeface(Typeface.MONOSPACE);
        output.setTextIsSelectable(true);output.setPadding(ui.dp(10),ui.dp(10),ui.dp(10),ui.dp(10));
        scroll.addView(output,new FrameLayout.LayoutParams(-1,-2));
        addView(scroll,new FrameLayout.LayoutParams(-1,-1));
        status=label("",12);status.setTextColor(0xFF8A8F95);status.setAlpha(.85f);
        addView(status,new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.END));
        addView(inputBar(),new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        scroll.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            float cell=output.getPaint().measureText("M");
            terminal.resize((int)((r-l-ui.dp(20))/Math.max(1,cell)),(int)((b-t-ui.dp(20))/Math.max(1,output.getLineHeight())));
        });
        terminal.changed=renderListener;render();
    }

    /** Hidden single-line composer; the IME sends through it, keys bar covers quick input. */
    private LinearLayout inputBar(){
        LinearLayout bar=new LinearLayout(getContext());bar.setOrientation(LinearLayout.VERTICAL);
        bar.setPadding(ui.dp(10),ui.dp(8),ui.dp(10),ui.dp(10));
        EditText composer=new EditText(getContext());composer.setTextColor(0xFFF2F2F2);composer.setHintTextColor(0xFF6E7379);
        composer.setHint(L10n.tr("输入命令"));composer.setSingleLine(true);
        composer.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4096)});
        composer.setBackground(ui.background(0xFF1C1D21,10));composer.setPadding(ui.dp(12),0,ui.dp(12),0);
        composer.setTextSize(13);composer.setTypeface(Typeface.MONOSPACE);
        composer.setImeOptions(EditorInfo.IME_ACTION_SEND);composer.setOnEditorActionListener((v,action,event)->{
            if(action==EditorInfo.IME_ACTION_SEND){input.setText(composer.getText());submit();return true;}return false;});
        input=composer;
        LinearLayout compose=new LinearLayout(getContext());compose.setGravity(Gravity.CENTER_VERTICAL);
        compose.addView(composer,new LinearLayout.LayoutParams(0,ui.dp(42),1));
        ImageView up=ui.glyph("chevron_up",0xFFB7BCC2);up.setPadding(ui.dp(10),ui.dp(10),ui.dp(4),ui.dp(10));
        up.setOnClickListener(v->toggleKeyboard());compose.addView(up,ui.size(34,42));
        bar.addView(compose);
        LinearLayout keys=new LinearLayout(getContext());keys.setGravity(Gravity.CENTER_VERTICAL);
        keys.setBackground(ui.background(0xFF2A2B30,24));keys.setPadding(ui.dp(8),ui.dp(6),ui.dp(8),ui.dp(6));
        key(keys,"↑","\u001b[A");key(keys,"↓","\u001b[B");key(keys,"←","\u001b[D");key(keys,"→","\u001b[C");
        key(keys,"Ctrl+C","\u0003");key(keys,"Ctrl+V",null);
        ImageView chat=ui.glyph("chat",0xFFB7BCC2);chat.setPadding(ui.dp(8),ui.dp(8),ui.dp(8),ui.dp(8));
        chat.setOnClickListener(v->toggleKeyboard());keys.addView(chat,ui.size(40,40));
        ImageView board=ui.glyph("keyboard",0xFFB7BCC2);board.setPadding(ui.dp(8),ui.dp(8),ui.dp(8),ui.dp(8));
        board.setOnClickListener(v->toggleKeyboard());keys.addView(board,ui.size(40,40));
        ImageView more=ui.glyph("chevron_up",0xFFB7BCC2);more.setPadding(ui.dp(8),ui.dp(8),ui.dp(8),ui.dp(8));
        more.setOnClickListener(v->toggleKeyboard());keys.addView(more,ui.size(40,40));
        bar.addView(keys,new LinearLayout.LayoutParams(-1,ui.dp(52)));
        return bar;
    }

    private void toggleKeyboard(){
        InputMethodManager imm=(InputMethodManager)getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if(input.hasFocus()){imm.hideSoftInputFromWindow(input.getWindowToken(),0);}
        else{input.requestFocus();imm.showSoftInput(input,0);}
    }

    private void submit(){
        String value=input.getText().toString();
        if(value.isEmpty()){input.requestFocus();return;}
        if(terminal.input(value+"\r",SystemClock.elapsedRealtime()))input.setText("");
        input.requestFocus();
    }

    private void key(LinearLayout row,String text,String bytes){
        if(bytes==null){ // Ctrl+V: paste clipboard into the composer instead of the wire.
            TextView chip=chip(text);chip.setOnClickListener(v->{
                android.content.ClipboardManager cm=(android.content.ClipboardManager)getContext().getSystemService(Context.CLIPBOARD_SERVICE);
                android.content.ClipData data=cm!=null?cm.getPrimaryClip():null;
                if(data!=null&&data.getItemCount()>0){CharSequence paste=data.getItemAt(0).coerceToText(getContext());if(paste!=null)input.getEditableText().append(paste);}
                input.requestFocus();});
            row.addView(chip);return;
        }
        TextView chip=chip(text);chip.setOnClickListener(v->{
            if(!terminal.input(bytes,SystemClock.elapsedRealtime()))status.setText(L10n.tr("按键未发送：终端不可写"));});
        row.addView(chip);
    }
    private TextView chip(String text){
        TextView c=new TextView(getContext());c.setText(text);c.setTextColor(0xFFE8EAED);c.setTextSize(13);
        c.setGravity(Gravity.CENTER);c.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        c.setBackground(ui.background(0xFF3A3B41,12));c.setPadding(ui.dp(10),0,ui.dp(10),0);
        c.setClickable(true);c.setFocusable(true);c.setMaxLines(1);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-2,ui.dp(38));p.rightMargin=ui.dp(6);
        c.setLayoutParams(p);return c;
    }
    private TextView label(String text,int size){
        TextView v=new TextView(getContext());v.setText(text);v.setTextSize(size);v.setTextColor(0xFFF2F2F2);
        v.setIncludeFontPadding(false);return v;
    }
    private void render(){
        status.setText(terminal.status);
        String text=terminal.transcript.text();
        if(!text.equals(rendered)){
            boolean follow=scroll.getScrollY()+scroll.getHeight()>=output.getHeight()-ui.dp(24);
            rendered=text;output.setText(text);
            if(follow)scroll.post(()->scroll.fullScroll(FOCUS_DOWN));
        }
        input.setEnabled(terminal.writable());
        if(terminal.transcript.unsupported)status.setText(L10n.tr("检测到未支持的屏幕控制，已过滤；当前为有界文本记录"));
    }
    @Override protected void onDetachedFromWindow(){if(terminal.changed==renderListener)terminal.changed=()->{};super.onDetachedFromWindow();}
    @Override protected void onAttachedToWindow(){super.onAttachedToWindow();terminal.changed=renderListener;render();}
}
