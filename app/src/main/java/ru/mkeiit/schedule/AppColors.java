package ru.mkeiit.schedule;

/** Shared palette for native widgets and the custom calendar ribbon. */
public final class AppColors {
    public final boolean dark;
    public final int background,surface,teacherCard,text,muted,accent,onAccent;
    private AppColors(boolean dark,int background,int surface,int teacherCard,int text,int muted,int accent,int onAccent){
        this.dark=dark;this.background=background;this.surface=surface;this.teacherCard=teacherCard;this.text=text;this.muted=muted;this.accent=accent;this.onAccent=onAccent;
    }
    public static boolean darkMode(String mode,boolean systemDark){
        if("dark".equals(mode))return true;
        if("light".equals(mode))return false;
        return systemDark;
    }
    public static AppColors palette(boolean dark){
        return dark?new AppColors(true,0xFF091E24,0xFF103036,0xFF16433F,0xFFEDF2FC,0xFFB4C0D5,0xFF82E4BF,0xFF08251F)
            :new AppColors(false,0xFFF1F7F4,0xFFFFFFFF,0xFFDDEFE8,0xFF133531,0xFF5E6B84,0xFF006951,0xFFFFFFFF);
    }
}
