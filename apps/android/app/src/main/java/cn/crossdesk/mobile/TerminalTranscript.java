package cn.crossdesk.mobile;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** Bounded line transcript, deliberately not a VT screen emulator. */
final class TerminalTranscript {
    static final int LIMIT=65536, LINE_LIMIT=4096;
    private final CharsetDecoder decoder=StandardCharsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE);
    private final ByteBuffer input=ByteBuffer.allocate(16388);
    private final StringBuilder history=new StringBuilder(), line=new StringBuilder();
    private int cursor, escape; // ESC, CSI, OSC, OSC-after-ESC; sequences never retained.
    boolean unsupported;
    void append(byte[] bytes) {
        if(bytes.length>16384)throw new IllegalArgumentException("chunk");
        input.put(bytes);input.flip();CharBuffer chars=CharBuffer.allocate(16388);
        decoder.decode(input,chars,false);input.compact();chars.flip();
        while(chars.hasRemaining())accept(chars.get());
    }
    private void accept(char c) {
        if(escape==3){if(c==7)escape=0;else if(c==27)escape=4;return;}
        if(escape==4){escape=c=='\\'?0:3;return;}
        if(escape==1){escape=c=='['?2:c==']'?3:0;if(escape==0)unsupported=true;return;}
        if(escape==2){if(c>=0x40&&c<=0x7e){if(c!='m')unsupported=true;escape=0;}return;}
        if(c==27){escape=1;return;}
        if(c=='\r'){cursor=0;return;}
        if(c=='\n'){history.append(line).append('\n');line.setLength(0);cursor=0;trim();return;}
        if(c=='\b'){cursor=Math.max(0,cursor-1);return;}
        if(c=='\t'){int end=Math.min(LINE_LIMIT,(cursor/8+1)*8);while(cursor<end)put(' ');return;}
        if(c<32||c==127)return;
        put(c);
    }
    private void put(char c){if(cursor>=LINE_LIMIT){unsupported=true;return;}if(cursor<line.length())line.setCharAt(cursor,c);else line.append(c);cursor++;}
    private void trim(){if(history.length()>LIMIT-LINE_LIMIT){int cut=history.length()-(LIMIT-LINE_LIMIT);if(cut<history.length()&&Character.isLowSurrogate(history.charAt(cut)))cut++;history.delete(0,cut);}}
    String text(){return history.toString()+line;}
}
