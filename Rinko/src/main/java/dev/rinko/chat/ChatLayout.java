package dev.rinko.chat;

final class ChatLayout {
    private ChatLayout() {}

    static int historyWidth(int width) {
        return Math.min(width-22,Math.clamp(width*3/5,184,320));
    }

    static int historyHeight(int height,int bottom) {
        return Math.min(bottom-23,Math.min(340,height*2/3));
    }

    static int previewWidth(int width) {
        return Math.min(width-24,Math.clamp(width*2/5,140,224));
    }

    static int previewRows(int height,int bottom) {
        int available=Math.min(bottom-8,height/4);
        return Math.clamp((available-8)/10,0,6);
    }
}
