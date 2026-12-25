package ru.mkeiit.schedule;

import android.app.*;
import android.os.Bundle;
import android.content.*;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.Editable;
import android.view.*;
import android.widget.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private Repository.Snapshot data=new Repository.Snapshot();
    private final ExecutorService teacherIo=Executors.newSingleThreadExecutor();
    private final LatestTeacherLoad teacherLoads=new LatestTeacherLoad();
    private final ExecutorService imageIo=Executors.newSingleThreadExecutor();
    private Teachers.State teacherData=new Teachers.State();
    private String selectedTeacherId,teacherQuery="",teacherProblem="";
    private LocalDate teacherDay=LocalDate.now(ZoneId.of("Europe/Moscow")),teacherStrip;
    private ListView teacherList;
    private int teacherListPosition,teacherListOffset;
    private long teacherRequest;
    private boolean teacherLoading,teacherCacheLoaded,groupCacheLoaded,restoreTeacherPending;

    private LinearLayout root,content,tabs;
    private LocalDate stripStart;
    private RadioGroup groups;
    private TextView status,groupTitle;
    private String selectedGroup;
    private long groupGeneration;
    private Future<?> runningRefresh;
    private Button refresh;
    private int subgroup,selectedTab;
    private LocalDate selectedDay=LocalDate.now(ZoneId.of("Europe/Moscow"));
    private boolean busy,resumed;
    private long groupRevision;
    private String syncNotice="";
    private final Runnable clearNotice=()->{syncNotice="";renderStatus();};
    private String error="";
    private Bitmap bellsBitmap;
    private Bells.Image bitmapSource,decodingSource;
    private int ink,muted,blue;
    private AppColors colors;
    private Dialog settingsDialog;
    private static final String DEVELOPER_TELEGRAM_USERNAME="endlessfacepalmss";
    private static final String DEVELOPER_TELEGRAM="https://t.me/"+DEVELOPER_TELEGRAM_USERNAME;
    private static final Locale RU=new Locale("ru");
    private int dp(float n){return (int)(getResources().getDisplayMetrics().density*n+.5f);}
    private LocalDate today(){return LocalDate.now(ZoneId.of("Europe/Moscow"));}
    @Override public void onCreate(Bundle state){
        colors=AppAppearance.colors(this);
        setTheme(getResources().getIdentifier(colors.dark?"AppThemeDark":"AppTheme","style",getPackageName()));
        super.onCreate(state);
        applyPalette();
        selectedGroup=GroupSettings.selected(this);
        subgroup=getPreferences(0).getInt("subgroup",0);
        if(state!=null){selectedDay=LocalDate.parse(state.getString("selectedDay",today().toString()));selectedTab=state.getInt("selectedTab",0);if(state.containsKey("stripStart"))stripStart=LocalDate.parse(state.getString("stripStart"));}
        if(state!=null){selectedTeacherId=state.getString("teacherId");teacherQuery=state.getString("teacherQuery","");teacherListPosition=state.getInt("teacherListPosition",0);teacherListOffset=state.getInt("teacherListOffset",0);teacherDay=LocalDate.parse(state.getString("teacherDay",today().toString()));if(state.containsKey("teacherStrip"))teacherStrip=LocalDate.parse(state.getString("teacherStrip"));}
        buildContent();DailyJob.schedule(this);
        if(state!=null && state.getBoolean("showSettings",false))root.post(()->{if(!isDestroyed())settings();});
        restoreTeacherPending=selectedTeacherId!=null;
    }
    private void tintRadio(RadioButton button){
        button.setButtonTintList(new android.content.res.ColorStateList(new int[][]{new int[]{android.R.attr.state_checked},new int[]{}},new int[]{blue,muted}));
    }
    private void applyPalette(){
        ink=colors.text;muted=colors.muted;blue=colors.accent;
        getWindow().setStatusBarColor(colors.background);getWindow().setNavigationBarColor(colors.background);
        int barFlags=getWindow().getDecorView().getSystemUiVisibility();
        int lightBars=View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        getWindow().getDecorView().setSystemUiVisibility(colors.dark?barFlags & ~lightBars:barFlags | lightBars);
    }
    private void buildContent(){
        rememberTeacherListPosition();
        root=column();root.setPadding(dp(12),dp(8),dp(12),dp(4));root.setBackgroundColor(colors.background);
        root.setOnApplyWindowInsetsListener((v,insets)->{
            root.setPadding(dp(12),dp(8)+insets.getSystemWindowInsetTop(),dp(12),dp(4)+insets.getSystemWindowInsetBottom());
            return insets.consumeSystemWindowInsets();
        });
        setContentView(root);
        LinearLayout header=row();header.setBackground(new WinterHeader());header.setPadding(dp(49),dp(18),dp(6),dp(14));
        groupTitle=text(selectedGroup,19,0xFFFFFFFF,true);groupTitle.setMaxLines(1);groupTitle.setHorizontallyScrolling(false);groupTitle.setEllipsize(TextUtils.TruncateAt.END);header.addView(groupTitle,new LinearLayout.LayoutParams(0,dp(44),1));
        refresh=action(header,"Обновить",()->update());refresh.setEnabled(!busy);
        action(header,"⋮",()->settings()).setContentDescription("Настройки");root.addView(header);
        status=text("Загрузка…",11,muted,false);status.setMaxLines(2);root.addView(status);
        tabs=row();root.addView(tabs);
        groups=new RadioGroup(this);groups.setOrientation(0);
        String[] names={"Все","Подгр. 1","Подгр. 2"};
        for(int i=0;i<3;i++){
            RadioButton b=new RadioButton(this);b.setId(100+i);b.setText(names[i]);b.setTextSize(13);b.setTextColor(ink);tintRadio(b);b.setPadding(0,0,0,0);
            groups.addView(b,new RadioGroup.LayoutParams(0,dp(40),1));
        }
        groups.check(100+subgroup);root.addView(groups);
        groups.setOnCheckedChangeListener((g,id)->{subgroup=id-100;getPreferences(0).edit().putInt("subgroup",subgroup).apply();render();});
        content=column();
        root.addView(content,new LinearLayout.LayoutParams(-1,0,1));
        render();if(busy)status.setText("Проверяем изменения…");
    }
    private boolean needsUpdate(){return data.weeks.isEmpty() || System.currentTimeMillis()-data.checked>=Repository.DAY || data.bells==null || (teacherCacheLoaded && teacherData.entries.isEmpty());}
    private void maybeUpdate(){if(!busy && groupCacheLoaded && needsUpdate())update();}
    @Override protected void onResume(){
        super.onResume();resumed=true;updateProgressHidden=false;
        AppUpdates.resume(this);AppUpdates.check(this,false);
        if(content!=null){
            loadGroupCache();
            teacherIo.submit(()->{
                Teachers.State cached=TeacherRepository.read(this);
                runOnUiThread(()->{if(isDestroyed())return;teacherCacheLoaded=true;if(acceptTeachers(cached))render();
                    if(restoreTeacherPending && selectedTeacherId!=null){restoreTeacherPending=false;loadTeacher(selectedTeacherId);}maybeUpdate();});
            });
        }
    }
    private void selectGroup(String group){
        if(group.equals(selectedGroup))return;
        GroupSettings.select(this,group);
        selectedGroup=group;
        groupGeneration++;
        if(runningRefresh!=null)runningRefresh.cancel(true);
        busy=false;
        refresh.setEnabled(true);
        groupTitle.setText(group);
        groupCacheLoaded=false;
        data=new Repository.Snapshot();
        error="";
        clearSyncNotice();
        render();
        loadGroupCache();
    }
    private void loadGroupCache(){
        final String group=selectedGroup;
        final long generation=groupGeneration,readingRevision=groupRevision;
        io.submit(()->{
            Repository.Snapshot cached=Repository.read(this,group);
            runOnUiThread(()->{
                if(isDestroyed() || generation!=groupGeneration || readingRevision!=groupRevision)return;
                boolean redraw=(!groupCacheLoaded || cached.checked>=data.checked) && applyGroupSnapshot(cached);
                groupCacheLoaded=true;
                if(redraw)render();else renderStatus();
                maybeUpdate();
            });
        });
    }
    @Override protected void onPause(){
        resumed=false;closeUpdateCheckProgress();AppUpdates.pause(this);clearSyncNotice();super.onPause();
    }
    private void clearSyncNotice(){
        syncNotice="";if(status!=null){status.removeCallbacks(clearNotice);renderStatus();}
    }
    private void showSyncNotice(String message){
        clearSyncNotice();if(!resumed || isDestroyed())return;
        syncNotice=message;renderStatus();status.postDelayed(clearNotice,3000);
    }
    private void update(){
        if(busy)return;clearSyncNotice();busy=true;error="";teacherProblem="";refresh.setEnabled(false);status.setText("Проверяем изменения…");
        final String refreshTeacher=selectedTab==1?selectedTeacherId:null;
        final LocalDate priorityDay=selectedDay;
        final String group=selectedGroup;
        final long generation=groupGeneration;
        runningRefresh=io.submit(()->{
            Repository.Snapshot fresh=null;String problem="";
            try{
                fresh=Repository.refresh(getApplicationContext(),group,priorityDay,
                    partial->runOnUiThread(()->{
                        if(isDestroyed() || generation!=groupGeneration)return;
                        status.setText("Расписание обновляется · проверяем остальные данные…");
                        if(applyGroupSnapshot(partial))render();
                    }),teachers->runOnUiThread(()->{
                        if(isDestroyed() || generation!=groupGeneration)return;
                        teacherCacheLoaded=true;
                        if(acceptTeachers(teachers))render();
                    }));
                if(refreshTeacher!=null && !TeacherRepository.read(getApplicationContext()).visited.contains(refreshTeacher))
                    TeacherRepository.refreshOne(getApplicationContext(),refreshTeacher,true);
            }catch(Exception e){problem="Не удалось обновить. Сохранённые данные доступны.";}
            final Repository.Snapshot result=fresh;final String message=problem;
            final Teachers.State teachers=TeacherRepository.read(getApplicationContext());
            runOnUiThread(()->{
                if(isDestroyed() || generation!=groupGeneration)return;
                if(result!=null)GroupSettings.saveCatalog(this,result.groups);
                busy=false;refresh.setEnabled(true);error=message;
                boolean redraw=acceptTeachers(teachers);
                if(result!=null)redraw=applyGroupSnapshot(result) || redraw;
                // The initially empty catalogue has a different message when checking ends.
                if(redraw || (selectedTab==1 && selectedTeacherId==null && teacherData.entries.isEmpty()))render();
                else renderStatus();
                if(result!=null && result.syncMessage!=null)showSyncNotice(result.syncMessage);
            });
        });
    }
    private boolean applyGroupSnapshot(Repository.Snapshot next){
        boolean redraw=false;
        if(selectedTab==0){
            redraw=data.weeks.size()!=next.weeks.size();
            for(int i=0;!redraw && i<data.weeks.size();i++){
                Timetable.Week old=data.weeks.get(i),fresh=next.weeks.get(i);
                redraw=old.days!=fresh.days
                    && !(old.fingerprint!=null && old.fingerprint.equals(fresh.fingerprint))
                    && !Timetable.sameDays(old,fresh);
            }
        }else if(selectedTab==2){
            Bells.Image old=data.bells,fresh=next.bells;
            redraw=!sameBellImage(old,fresh) || !Objects.equals(data.bellsError,next.bellsError)
                || (old!=null && fresh!=null && (!Objects.equals(old.title,fresh.title) || bellsStale(old)!=bellsStale(fresh)));
        }
        data=next;groupRevision++;groupCacheLoaded=true;
        return redraw;
    }

    private void renderStatus(){
        if(status==null || busy)return;
        if(!error.isEmpty()){status.setText(error);return;}
        if(!syncNotice.isEmpty()){status.setText(syncNotice);return;}
        if(selectedTab==1){
            if(selectedTeacherId!=null){
                Teachers.Schedule schedule=teacherData.schedules.get(selectedTeacherId);
                String problem=!teacherProblem.isEmpty()?teacherProblem:teacherData.errors.get(selectedTeacherId);
                String checked=schedule==null?"Расписание ещё не загружено":checkedAt(schedule.checked);
                status.setText(teacherLoading?(schedule==null?"Загружаем расписание преподавателя…":checked+" · проверяем обновления…"):
                    problem!=null && !problem.isEmpty()?problem:checked+(schedule!=null && System.currentTimeMillis()-schedule.checked>=Repository.DAY?" · данные старше суток":""));
                return;
            }
            if(!teacherData.error.isEmpty()){status.setText(teacherData.error);return;}
        }
        String checked=data.checked==0?"Ещё не загружено":checkedAt(data.checked);
        status.setText(checked+(data.checked>0 && System.currentTimeMillis()-data.checked>=Repository.DAY?" · данные старше суток":" · ежедневно"));
    }
    private static String checkedAt(long time){
        return "Проверено "+DateTimeFormatter.ofPattern("dd.MM HH:mm",RU).format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()));
    }
    private void render(){
        if(content==null)return;
        rememberTeacherListPosition();
        teacherList=null;
        tabs.removeAllViews();
        String[] names={"Расписание","Преподаватели","Звонки"};
        for(int i=0;i<3;i++){
            final int tab=i;TextView t=text(names[i],15,selectedTab==i?colors.onAccent:blue,true);t.setGravity(Gravity.CENTER);t.setMaxLines(1);t.setHorizontallyScrolling(false);t.setTextSize(i==1?12:15);t.setAutoSizeTextTypeUniformWithConfiguration(9,i==1?12:15,1,android.util.TypedValue.COMPLEX_UNIT_SP);
            t.setBackground(background(selectedTab==i?blue:colors.surface,10));t.setSelected(selectedTab==i);t.setFocusable(true);
            t.setOnClickListener(v->{selectedTab=tab;render();});
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(40),1);lp.setMargins(0,dp(4),dp(4),dp(4));tabs.addView(t,lp);
        }
        groups.setVisibility(selectedTab==0?View.VISIBLE:View.GONE);content.removeAllViews();
        renderStatus();
        if(selectedTab==2){renderBells();return;}
        if(selectedTab==1){renderTeachers();return;}
        renderWeek();
        TextView day=text((selectedDay.equals(today())?"Сегодня · ":"")+selectedDay.format(DateTimeFormatter.ofPattern("EEEE, d MMMM",RU)),15,ink,true);
        content.addView(day,new LinearLayout.LayoutParams(-1,dp(30)));
        Timetable.Week week=weekFor(selectedDay);
        if(week==null){
            String emptyMessage=data.weeks.isEmpty()
                ? "Нажмите «Обновить», чтобы загрузить расписание "+selectedGroup+"."
                : "На эту дату нет загруженного расписания. Выберите день с точкой или обновите данные.";
            TextView message=text(emptyMessage,16,muted,false);
            content.addView(message,new LinearLayout.LayoutParams(-1,0,1));return;
        }
        List<Timetable.Lesson> lessons=lessonsFor(selectedDay);
        if(lessons.isEmpty()){
            TextView empty=text("Занятий нет"+(subgroup==0?"":" для подгруппы "+subgroup),20,muted,false);empty.setGravity(Gravity.CENTER);
            content.addView(empty,new LinearLayout.LayoutParams(-1,0,1));return;
        }
        LinearLayout columns=row();
        TextView numberHeading=text("№",11,muted,true);numberHeading.setGravity(Gravity.CENTER);
        columns.addView(numberHeading,new LinearLayout.LayoutParams(dp(28),dp(22)));
        if(subgroup==0){
            for(int group=1;group<=2;group++){
                TextView heading=text("Подгруппа "+group,11,muted,true);heading.setGravity(Gravity.CENTER);
                columns.addView(heading,new LinearLayout.LayoutParams(0,dp(22),1));
            }
        }
        content.addView(columns);
        LinearLayout table=column();content.addView(table,new LinearLayout.LayoutParams(-1,0,1));
        int count=6;for(Timetable.Lesson lesson:lessons)count=Math.max(count,lesson.number);
        for(int number=1;number<=count;number++){
            LinearLayout line=row();line.setBackground(background(colors.surface,10));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,0,1);lp.setMargins(0,dp(2),0,dp(2));table.addView(line,lp);
            TextView n=text(String.valueOf(number),15,blue,true);n.setGravity(Gravity.CENTER);line.addView(n,new LinearLayout.LayoutParams(dp(28),-1));
            List<Timetable.Lesson> pair=new ArrayList<>();for(Timetable.Lesson l:lessons)if(l.number==number)pair.add(l);
            boolean common=false;for(Timetable.Lesson l:pair)if(l.subgroup==0)common=true;
            if(subgroup==0 && !common){lessonCell(line,pair,1);lessonCell(line,pair,2);}else lessonCell(line,pair,0);
        }
    }
    private void lessonCell(LinearLayout row,List<Timetable.Lesson> pair,int group){
        StringBuilder value=new StringBuilder();
        for(Timetable.Lesson l:pair)if(group==0||l.subgroup==0||l.subgroup==group){
            if(value.length()>0)value.append("\n");
            value.append(l.subject);if(!l.room.isEmpty())value.append(" · ").append(l.room);
            if(!l.teacher.isEmpty())value.append("\n").append(l.teacher);
        }
        TextView cell=text(value.length()==0?"—":value.toString(),14,value.length()==0?muted:ink,false);
        boolean shared=false;for(Timetable.Lesson l:pair)if(l.subgroup==0)shared=true;
        if(value.length()==0 || subgroup!=0 || (shared && group==0))cell.setGravity(Gravity.CENTER);
        cell.setPadding(dp(5),dp(2),dp(5),dp(2));cell.setMaxLines(4);cell.setEllipsize(TextUtils.TruncateAt.END);
        cell.setAutoSizeTextTypeUniformWithConfiguration(9,14,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        row.addView(cell,new LinearLayout.LayoutParams(0,-1,1));
    }
    private void renderWeek(){
        if(stripStart==null)stripStart=selectedDay.with(DayOfWeek.MONDAY);
        LinearLayout nav=row();
        action(nav,"‹",()->{stripStart=stripStart.minusWeeks(1);render();}).setContentDescription("Предыдущая неделя");
        TextView month=text(stripStart.plusDays(3).format(DateTimeFormatter.ofPattern("LLLL yyyy",RU))+" ▾",14,ink,true);month.setGravity(Gravity.CENTER);month.setFocusable(true);month.setOnClickListener(v->pickDate());
        nav.addView(month,new LinearLayout.LayoutParams(0,dp(40),1));
        action(nav,"Сегодня",()->{selectedDay=today();stripStart=null;render();});
        action(nav,"›",()->{stripStart=stripStart.plusWeeks(1);render();}).setContentDescription("Следующая неделя");content.addView(nav);
        DayStrip dates=new DayStrip(this,stripStart,selectedDay,date->!lessonsFor(date).isEmpty(),date->weekFor(date)!=null);
        dates.setListener((date,first)->{selectedDay=date;stripStart=first;render();});
        LinearLayout.LayoutParams datesLayout=new LinearLayout.LayoutParams(-1,dp(44));datesLayout.topMargin=dp(8);
        content.addView(dates,datesLayout);
    }
    private void pickDate(){showCalendar(selectedDay,day->{selectedDay=day;stripStart=null;render();});}
    private void showCalendar(LocalDate initial,java.util.function.Consumer<LocalDate> onSelect){
        Dialog dialog=new Dialog(this);dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LocalDate[] chosen={initial};YearMonth[] visible={YearMonth.from(initial)};
        LinearLayout panel=column();panel.setPadding(dp(16),dp(16),dp(16),dp(12));panel.setBackground(background(colors.background,24));
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.addView(panel);
        TextView caption=text("Выберите дату",14,muted,false);panel.addView(caption);
        TextView selection=text("",22,ink,true);selection.setPadding(0,dp(8),0,dp(12));panel.addView(selection);
        LinearLayout nav=row();panel.addView(nav);
        LinearLayout grid=column();grid.setPadding(0,dp(8),0,dp(8));panel.addView(grid);
        Runnable[] draw={null};
        draw[0]=()->{
            selection.setText(chosen[0].format(DateTimeFormatter.ofPattern("EEE, d MMMM yyyy",RU)));
            nav.removeAllViews();
            action(nav,"‹",()->{visible[0]=visible[0].minusMonths(1);draw[0].run();}).setContentDescription("Предыдущий месяц");
            TextView month=text(visible[0].atDay(1).format(DateTimeFormatter.ofPattern("LLLL yyyy",RU)),16,ink,true);month.setGravity(Gravity.CENTER);nav.addView(month,new LinearLayout.LayoutParams(0,dp(48),1));
            action(nav,"›",()->{visible[0]=visible[0].plusMonths(1);draw[0].run();}).setContentDescription("Следующий месяц");
            grid.removeAllViews();LinearLayout weekdays=row();grid.addView(weekdays);
            for(String name:new String[]{"пн","вт","ср","чт","пт","сб","вс"}){TextView label=text(name,12,muted,true);label.setGravity(Gravity.CENTER);weekdays.addView(label,new LinearLayout.LayoutParams(0,dp(32),1));}
            List<LocalDate> dates=CalendarDates.cells(visible[0]);
            for(int week=0;week<6;week++){
                LinearLayout line=row();grid.addView(line);
                for(int column=0;column<7;column++){
                    int index=week*7+column;LocalDate date=index<dates.size()?dates.get(index):null;
                    TextView cell=text(date==null?"":String.valueOf(date.getDayOfMonth()),16,ink,false);cell.setGravity(Gravity.CENTER);cell.setIncludeFontPadding(false);
                    LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(42),1);lp.setMargins(dp(1),dp(1),dp(1),dp(1));line.addView(cell,lp);
                    if(date==null)continue;
                    boolean selected=date.equals(chosen[0]);GradientDrawable fill=background(selected?blue:colors.surface,12);
                    if(date.equals(today()) && !selected)fill.setStroke(dp(1),blue);
                    cell.setTextColor(selected?colors.onAccent:ink);if(selected)cell.setTypeface(null,Typeface.BOLD);
                    cell.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x338EAEFF),fill,background(0xFFFFFFFF,12)));
                    cell.setFocusable(true);cell.setContentDescription(date.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy",RU)));cell.setSelected(selected);
                    cell.setOnClickListener(v->{chosen[0]=date;draw[0].run();});
                }
            }
        };
        LinearLayout footer=row();panel.addView(footer);
        action(footer,"Сегодня",()->{chosen[0]=today();visible[0]=YearMonth.from(chosen[0]);draw[0].run();});
        footer.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));
        action(footer,"Отмена",()->dialog.dismiss());
        action(footer,"Выбрать",()->{dialog.dismiss();onSelect.accept(chosen[0]);});
        draw[0].run();dialog.setContentView(scroll);dialog.show();
        dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        android.util.DisplayMetrics metrics=getResources().getDisplayMetrics();
        dialog.getWindow().setLayout(Math.min(metrics.widthPixels-dp(24),dp(400)),Math.min(metrics.heightPixels-dp(80),dp(540)));
    }

    private boolean acceptTeachers(Teachers.State state){
        if(state.revision<teacherData.revision)return false;
        Teachers.State old=teacherData;
        teacherData=state;
        if(selectedTab!=1)return false;
        if(selectedTeacherId==null)return !Objects.equals(old.error,state.error) || !Teachers.sameEntries(old.entries,state.entries);
        Teachers.Schedule previous=old.schedules.get(selectedTeacherId),next=state.schedules.get(selectedTeacherId);
        Teachers.Entry oldEntry=old.entries.get(selectedTeacherId),entry=state.entries.get(selectedTeacherId);
        return (previous==null ? next!=null : next==null || previous.checked!=next.checked)
            || !Objects.equals(oldEntry==null?null:oldEntry.name,entry==null?null:entry.name)
            || !Objects.equals(old.errors.get(selectedTeacherId),state.errors.get(selectedTeacherId));
    }
    private void openTeacher(String id){
        selectedTeacherId=id;teacherDay=today();teacherStrip=null;loadTeacher(id);
    }
    private void loadTeacher(String id){
        final long request=++teacherRequest;
        teacherLoading=true;teacherProblem="";
        if(selectedTab==1)render();
        teacherLoads.submit(()->{
            Teachers.State loaded;String problem="";
            try{loaded=TeacherRepository.refreshOne(getApplicationContext(),id,false);}
            catch(Exception e){
                if(Thread.currentThread().isInterrupted())return;
                loaded=TeacherRepository.read(getApplicationContext());
                problem="Не удалось загрузить расписание. Проверьте интернет или нажмите «Обновить».";
            }
            final Teachers.State result=loaded;final String message=problem;
            runOnUiThread(()->{
                if(isDestroyed() || request!=teacherRequest || !id.equals(selectedTeacherId))return;
                acceptTeachers(result);teacherLoading=false;teacherProblem=message;
                if(selectedTab==1)render();
            });
        });
    }
    private void backToTeachers(){
        teacherLoads.cancel();selectedTeacherId=null;teacherRequest++;teacherLoading=false;teacherProblem="";render();
    }
    @Override public void onBackPressed(){if(selectedTab==1 && selectedTeacherId!=null){backToTeachers();return;}super.onBackPressed();}
    private void rememberTeacherListPosition(){
        if(teacherList!=null && teacherList.getChildCount()>0){
            teacherListPosition=teacherList.getFirstVisiblePosition();
            teacherListOffset=teacherList.getChildAt(0).getTop();
        }
    }
    private void renderTeachers(){
        if(selectedTeacherId!=null){renderTeacherSchedule();return;}
        EditText search=new EditText(this);search.setSingleLine(true);search.setTextSize(15);search.setHint("Поиск по фамилии");search.setContentDescription("Поиск преподавателя по фамилии");search.setText(teacherQuery);
        search.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        content.addView(search,new LinearLayout.LayoutParams(-1,dp(44)));
        FrameLayout results=new FrameLayout(this);
        content.addView(results,new LinearLayout.LayoutParams(-1,0,1));
        ListView list=new ListView(this);teacherList=list;
        list.setDivider(new android.graphics.drawable.ColorDrawable(colors.background));list.setDividerHeight(dp(4));
        list.setSelector(new android.graphics.drawable.ColorDrawable((blue & 0x00FFFFFF) | 0x24000000));
        list.setDrawSelectorOnTop(true);
        results.addView(list,new FrameLayout.LayoutParams(-1,-1));
        TextView empty=text("",16,muted,false);
        results.addView(empty,new FrameLayout.LayoutParams(-1,-2));
        list.setEmptyView(empty);
        TeacherListAdapter adapter=new TeacherListAdapter(empty);
        adapter.filter(teacherQuery);
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent,card,position,id)->{
            ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(card.getWindowToken(),0);
            openTeacher(adapter.getItem(position).id);
        });
        if(adapter.getCount()>0)list.setSelectionFromTop(Math.min(teacherListPosition,adapter.getCount()-1),teacherListOffset);
        search.addTextChangedListener(new TextWatcher(){
            @Override public void beforeTextChanged(CharSequence text,int start,int count,int after){}
            @Override public void onTextChanged(CharSequence text,int start,int before,int count){
                teacherQuery=text.toString();teacherListPosition=0;teacherListOffset=0;
                adapter.filter(teacherQuery);list.setSelectionFromTop(0,0);
            }
            @Override public void afterTextChanged(Editable value){}
        });
    }
    private static String searchKey(String value){return value.toLowerCase(RU).replace('ё','е');}
    private final class TeacherListAdapter extends BaseAdapter {
        private final TextView empty;
        private final List<Teachers.Entry> entries=new ArrayList<>(teacherData.entries.values());
        private final List<String> names=new ArrayList<>();
        private final List<Teachers.Entry> matches=new ArrayList<>();
        TeacherListAdapter(TextView empty){
            this.empty=empty;
            for(Teachers.Entry entry:entries)names.add(searchKey(entry.name));
        }
        void filter(String value){
            String query=searchKey(value.trim());
            matches.clear();
            for(int i=0;i<entries.size();i++)if(names.get(i).contains(query))matches.add(entries.get(i));
            empty.setText(entries.isEmpty()?(busy?"Загружаем список преподавателей…":"Список ещё не загружен. Нажмите «Обновить»."):"Преподаватели не найдены");
            notifyDataSetChanged();
        }
        @Override public int getCount(){return matches.size();}
        @Override public Teachers.Entry getItem(int position){return matches.get(position);}
        @Override public long getItemId(int position){return position;}
        @Override public View getView(int position,View recycled,ViewGroup parent){
            TextView card=(TextView)recycled;
            if(card==null){
                card=text("",16,ink,true);card.setGravity(Gravity.CENTER);card.setPadding(dp(8),dp(8),dp(8),dp(8));
                card.setBackground(background(colors.teacherCard,8));
                card.setLayoutParams(new AbsListView.LayoutParams(-1,dp(48)));
            }
            String name=getItem(position).name;
            card.setText(name);card.setContentDescription(name+". Открыть расписание");
            return card;
        }
    }
    private void renderTeacherSchedule(){
        Teachers.Entry entry=teacherData.entries.get(selectedTeacherId);Teachers.Schedule schedule=teacherData.schedules.get(selectedTeacherId);
        LinearLayout header=row();header.setBackground(new WinterHeader());header.setPadding(dp(49),dp(18),dp(6),dp(14));action(header,"‹ К списку",()->backToTeachers());
        String name=entry!=null?entry.name:schedule!=null && !schedule.weeks.isEmpty()?schedule.weeks.get(0).name:"Преподаватель";
        TextView title=text(name,17,0xFFFFFFFF,true);title.setMaxLines(2);header.addView(title,new LinearLayout.LayoutParams(0,dp(44),1));content.addView(header);
        renderTeacherCalendar(schedule);
        TextView date=text((teacherDay.equals(today())?"Сегодня · ":"")+teacherDay.format(DateTimeFormatter.ofPattern("EEEE, d MMMM",RU)),15,ink,true);content.addView(date,new LinearLayout.LayoutParams(-1,dp(30)));
        Teachers.Week week=Teachers.week(schedule,teacherDay);
        if(week==null){TextView message=text(schedule==null?(teacherLoading?"Загружаем расписание…":"Нет сохранённого расписания. Для первой загрузки нужен интернет."):"На эту дату нет загруженного расписания. Выберите отмеченный день или нажмите «Обновить».",16,muted,false);content.addView(message,new LinearLayout.LayoutParams(-1,0,1));return;}
        List<Teachers.Lesson> lessons=week.days.get(teacherDay);
        if(lessons.isEmpty()){TextView empty=text("Занятий нет",20,muted,false);empty.setGravity(Gravity.CENTER);content.addView(empty,new LinearLayout.LayoutParams(-1,0,1));return;}
        LinearLayout columns=row();columns.addView(text("№",11,muted,true),new LinearLayout.LayoutParams(dp(28),dp(22)));columns.addView(text("Группа · предмет · кабинет",11,muted,false));content.addView(columns);
        LinearLayout table=column();content.addView(table,new LinearLayout.LayoutParams(-1,0,1));int count=6;for(Teachers.Lesson lesson:lessons)count=Math.max(count,lesson.number);
        boolean zero=false;for(Teachers.Lesson lesson:lessons)if(lesson.number==0)zero=true;
        for(int number=zero?0:1;number<=count;number++){
            LinearLayout line=row();line.setBackground(background(colors.surface,10));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,0,1);lp.setMargins(0,dp(2),0,dp(2));table.addView(line,lp);
            TextView n=text(String.valueOf(number),15,blue,true);n.setGravity(Gravity.CENTER);line.addView(n,new LinearLayout.LayoutParams(dp(28),-1));StringBuilder value=new StringBuilder();
            for(Teachers.Lesson lesson:lessons)if(lesson.number==number){if(value.length()>0)value.append("\n");if(!lesson.group.isEmpty())value.append(lesson.group).append(" · ");value.append(lesson.subject);if(!lesson.room.isEmpty())value.append("\nКабинет ").append(lesson.room);}
            TextView cell=text(value.length()==0?"—":value.toString(),14,value.length()==0?muted:ink,false);cell.setGravity(Gravity.CENTER);cell.setPadding(dp(5),dp(2),dp(5),dp(2));cell.setAutoSizeTextTypeUniformWithConfiguration(8,14,1,android.util.TypedValue.COMPLEX_UNIT_SP);line.addView(cell,new LinearLayout.LayoutParams(0,-1,1));
        }
    }
    private void renderTeacherCalendar(Teachers.Schedule schedule){
        if(teacherStrip==null)teacherStrip=teacherDay.with(DayOfWeek.MONDAY);
        LinearLayout nav=row();action(nav,"‹",()->{teacherStrip=teacherStrip.minusWeeks(1);render();}).setContentDescription("Предыдущая неделя преподавателя");
        TextView month=text(teacherStrip.plusDays(3).format(DateTimeFormatter.ofPattern("LLLL yyyy",RU))+" ▾",14,ink,true);month.setGravity(Gravity.CENTER);month.setFocusable(true);month.setOnClickListener(v->showCalendar(teacherDay,day->{teacherDay=day;teacherStrip=null;render();}));nav.addView(month,new LinearLayout.LayoutParams(0,dp(40),1));
        action(nav,"Сегодня",()->{teacherDay=today();teacherStrip=null;render();});action(nav,"›",()->{teacherStrip=teacherStrip.plusWeeks(1);render();}).setContentDescription("Следующая неделя преподавателя");content.addView(nav);
        DayStrip strip=new DayStrip(this,teacherStrip,teacherDay,day->!Teachers.lessons(schedule,day).isEmpty(),day->Teachers.week(schedule,day)!=null);strip.setListener((day,first)->{teacherDay=day;teacherStrip=first;render();});LinearLayout.LayoutParams stripLayout=new LinearLayout.LayoutParams(-1,dp(44));stripLayout.topMargin=dp(8);content.addView(strip,stripLayout);
    }
    private static boolean sameBellImage(Bells.Image first,Bells.Image second){
        return first==second || (first!=null && second!=null &&
            (first.bytes==second.bytes || (first.fingerprint!=null && first.fingerprint.equals(second.fingerprint))));
    }
    private static boolean bellsStale(Bells.Image image){return System.currentTimeMillis()-image.checked>=Repository.DAY;}
    private void decodeBells(Bells.Image source){
        if(sameBellImage(source,decodingSource))return;
        decodingSource=source;
        imageIo.execute(()->{
            Bitmap decoded=BitmapFactory.decodeByteArray(source.bytes,0,source.bytes.length);
            runOnUiThread(()->{
                if(isDestroyed() || decodingSource!=source)return;
                decodingSource=null;
                if(!sameBellImage(data.bells,source))return;
                bitmapSource=source;bellsBitmap=decoded;
                if(selectedTab==2)render();
            });
        });
    }
    private void renderBells(){
        Bells.Image bells=data.bells;
        if(bells==null||bells.bytes==null){content.addView(text("Нажмите «Обновить» с включённым интернетом, чтобы загрузить звонки.",16,muted,false));return;}
        TextView title=text(bells.title,14,ink,true);title.setMaxLines(2);content.addView(title);
        if(data.bellsError!=null)content.addView(text("Не удалось обновить звонки · сохранённый оригинал",11,muted,false));
        if(bellsStale(bells))content.addView(text("Изображение старше суток",11,muted,false));
        if(!sameBellImage(bitmapSource,bells)){
            content.addView(text("Загружаем изображение…",14,muted,false));
            decodeBells(bells);
            return;
        }
        Bitmap bitmap=bellsBitmap;
        if(bitmap==null){content.addView(text("Не удалось открыть изображение звонков.",14,muted,false));return;}
        ZoomImageView image=new ZoomImageView(this,bitmap);image.setBackgroundColor(colors.surface);
        image.setContentDescription("Расписание звонков. Разведите два пальца для увеличения. Нажмите, чтобы открыть на весь экран.");image.setFocusable(true);image.setOnClickListener(v->fullscreenBells(bitmap));
        content.addView(image,new LinearLayout.LayoutParams(-1,0,1));
        TextView hint=text("Два пальца — масштаб · нажатие — весь экран",11,muted,false);hint.setGravity(Gravity.CENTER);content.addView(hint,new LinearLayout.LayoutParams(-1,dp(24)));
    }
    private void fullscreenBells(Bitmap bitmap){
        Dialog dialog=new Dialog(this,colors.dark?android.R.style.Theme_Material_NoActionBar_Fullscreen:android.R.style.Theme_Material_Light_NoActionBar_Fullscreen);
        LinearLayout box=column();box.setBackgroundColor(colors.surface);
        ZoomImageView image=new ZoomImageView(this,bitmap);image.setContentDescription("Расписание звонков. Два пальца — масштаб, перетаскивание — перемещение.");box.addView(image,new LinearLayout.LayoutParams(-1,0,1));
        action(box,"Закрыть",()->dialog.dismiss());dialog.setContentView(box);dialog.show();dialog.getWindow().setLayout(-1,-1);
    }
    private Timetable.Week weekFor(LocalDate day){for(Timetable.Week week:data.weeks)if(week.days.containsKey(day))return week;return null;}
    private List<Timetable.Lesson> lessonsFor(LocalDate day){
        List<Timetable.Lesson> result=new ArrayList<>();Timetable.Week week=weekFor(day);
        if(week!=null)for(Timetable.Lesson l:week.days.get(day))if(subgroup==0||l.subgroup==0||l.subgroup==subgroup)result.add(l);return result;
    }
    private LinearLayout column(){LinearLayout v=new LinearLayout(this);v.setOrientation(1);return v;}
    private LinearLayout row(){LinearLayout v=new LinearLayout(this);v.setOrientation(0);v.setGravity(Gravity.CENTER_VERTICAL);return v;}
    private TextView text(String value,int size,int color,boolean bold){TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(color);t.setGravity(Gravity.CENTER_VERTICAL);t.setPadding(0,dp(2),0,dp(2));if(bold)t.setTypeface(null,Typeface.BOLD);return t;}
    private GradientDrawable background(int color,int radius){GradientDrawable bg=new GradientDrawable();bg.setColor(color);bg.setCornerRadius(dp(radius));return bg;}
    private Button action(LinearLayout parent,String title,Runnable callback){
        boolean primary=title.equals("Обновить") || title.equals("Выбрать") || title.equals("Скачать"),iconOnly=title.equals("⋮") || title.equals("‹") || title.equals("›");
        int icon=title.equals("Обновить")?AppIcon.REFRESH:title.equals("⋮")?AppIcon.SETTINGS:title.equals("Закрыть")?AppIcon.CLOSE:title.equals("›")?AppIcon.RIGHT:title.equals("Сегодня")?AppIcon.CALENDAR:AppIcon.LEFT;
        String label=title.equals("‹ К списку")?"К списку":title;
        int foreground=primary?colors.onAccent:blue;
        Button button=new Button(this);button.setText(iconOnly?"":label);button.setTextSize(12);button.setLetterSpacing(0);button.setAllCaps(false);button.setTypeface(null,Typeface.BOLD);button.setGravity(Gravity.CENTER);button.setIncludeFontPadding(false);
        button.setMaxLines(1);button.setHorizontallyScrolling(false);button.setMinWidth(0);button.setMinimumWidth(0);button.setMinHeight(0);button.setMinimumHeight(0);button.setPadding(dp(iconOnly?13:10),0,dp(iconOnly?13:10),0);
        android.content.res.ColorStateList textColors=new android.content.res.ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},new int[]{muted,foreground});
        button.setTextColor(textColors);button.setBackgroundTintList(null);button.setStateListAnimator(null);button.setElevation(0);
        GradientDrawable normal=background(primary?blue:colors.teacherCard,12);
        if(!primary)normal.setStroke(dp(1),colors.dark?0xFF34445F:0xFFDDE5F3);
        android.graphics.drawable.StateListDrawable states=new android.graphics.drawable.StateListDrawable();states.addState(new int[]{-android.R.attr.state_enabled},background(colors.surface,12));states.addState(new int[]{},normal);
        android.graphics.drawable.RippleDrawable ripple=new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf((foreground & 0x00FFFFFF) | 0x33000000),states,background(0xFFFFFFFF,12));button.setBackground(ripple);
        AppIcon drawable=new AppIcon(icon,foreground);drawable.setBounds(0,0,dp(18),dp(18));drawable.setTintList(textColors);button.setCompoundDrawables(title.equals("Отмена") || title.equals("Выбрать") || title.equals("Проверить обновления") || title.equals("Повторить") || title.equals("Настройки") || title.equals("Установить") || title.equals("Скачать") || title.equals("Позже")?null:drawable,null,null,null);button.setCompoundDrawablePadding(iconOnly?0:dp(5));
        String description=title.equals("⋮")?"Настройки":title.equals("‹")?"Предыдущая неделя":title.equals("›")?"Следующая неделя":label;button.setContentDescription(description);button.setTooltipText(description);
        button.setOnClickListener(v->callback.run());LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(iconOnly?dp(44):-2,dp(44));lp.setMargins(dp(2),dp(2),dp(2),dp(2));if(parent.getOrientation()==LinearLayout.VERTICAL)lp.gravity=Gravity.CENTER_HORIZONTAL;parent.addView(button,lp);return button;
    }
    private void open(String url){try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)));}catch(ActivityNotFoundException e){showSyncNotice("Браузер не установлен");}}
    void showUpdateDialog(String title,String message){showUpdateDialog(title,message,null,null);}
    void showUpdateDialog(String title,String message,String actionLabel,Runnable callback){showUpdateDialog(title,message,"Закрыть",actionLabel,callback);}
    void showUpdateDialog(String title,String message,String cancelLabel,String actionLabel,Runnable callback){
        if(isFinishing() || isDestroyed())return;
        Dialog dialog=new Dialog(this);dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel=column();panel.setPadding(dp(20),dp(18),dp(20),dp(16));panel.setBackground(background(colors.background,20));
        TextView heading=text(title,20,ink,true);heading.setPadding(0,0,0,dp(10));panel.addView(heading);
        TextView body=text(message,15,muted,false);body.setGravity(Gravity.START);body.setLineSpacing(dp(3),1f);panel.addView(body);
        LinearLayout footer=row();footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);LinearLayout.LayoutParams spacing=new LinearLayout.LayoutParams(-1,-2);spacing.topMargin=dp(14);panel.addView(footer,spacing);
        action(footer,cancelLabel,()->dialog.dismiss());
        if(callback!=null)action(footer,actionLabel,()->{dialog.dismiss();callback.run();});
        dialog.setContentView(panel);dialog.show();
        dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        dialog.getWindow().setLayout(Math.min(getResources().getDisplayMetrics().widthPixels-dp(24),dp(400)),WindowManager.LayoutParams.WRAP_CONTENT);
    }
    private Dialog updateCheckProgress;
    void showUpdateCheckProgress(){
        if(!resumed || isFinishing() || isDestroyed() || updateCheckProgress!=null)return;
        Dialog dialog=new Dialog(this);dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel=column();panel.setPadding(dp(20),dp(20),dp(20),dp(20));panel.setBackground(background(colors.background,20));
        panel.addView(text("Проверяются обновления",20,ink,true));
        ProgressBar bar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);bar.setIndeterminate(true);
        bar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(blue));
        LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(-1,dp(10));size.setMargins(0,dp(18),0,dp(4));panel.addView(bar,size);
        dialog.setCancelable(false);dialog.setContentView(panel);dialog.show();dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        dialog.getWindow().setLayout(Math.min(getResources().getDisplayMetrics().widthPixels-dp(24),dp(400)),WindowManager.LayoutParams.WRAP_CONTENT);
        updateCheckProgress=dialog;
    }
    void closeUpdateCheckProgress(){if(updateCheckProgress!=null){updateCheckProgress.dismiss();updateCheckProgress=null;}}
    private boolean updateProgressHidden;
    boolean isUpdateForeground(){return resumed;}
    private Dialog updateProgressDialog;
    private TextView updateProgressLabel;
    private ProgressBar updateProgressBar;
    void showDownloadProgress(String version,long done,long total){
        if(!resumed || updateProgressHidden || isFinishing() || isDestroyed())return;
        if(updateProgressDialog==null){
            Dialog dialog=new Dialog(this);dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            LinearLayout panel=column();panel.setPadding(dp(20),dp(18),dp(20),dp(16));panel.setBackground(background(colors.background,20));
            panel.addView(text("Загрузка обновления "+version,20,ink,true));
            updateProgressLabel=text("Подготовка загрузки…",14,muted,false);panel.addView(updateProgressLabel);
            updateProgressBar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);updateProgressBar.setMax(100);
            updateProgressBar.setProgressTintList(android.content.res.ColorStateList.valueOf(blue));updateProgressBar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(colors.teacherCard));updateProgressBar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(blue));
            LinearLayout.LayoutParams bar=new LinearLayout.LayoutParams(-1,dp(10));bar.setMargins(0,dp(12),0,dp(12));panel.addView(updateProgressBar,bar);
            LinearLayout footer=row();footer.setGravity(Gravity.END);panel.addView(footer);action(footer,"Закрыть",()->{updateProgressHidden=true;dialog.dismiss();});
            dialog.setOnDismissListener(d->{if(updateProgressDialog==dialog)updateProgressDialog=null;});
            dialog.setContentView(panel);dialog.show();dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);dialog.getWindow().setLayout(Math.min(getResources().getDisplayMetrics().widthPixels-dp(24),dp(400)),WindowManager.LayoutParams.WRAP_CONTENT);
            updateProgressDialog=dialog;
        }
        boolean known=total>0;updateProgressBar.setIndeterminate(!known);
        if(known){int percent=(int)Math.min(100,Math.max(0,done*100.0/total));updateProgressBar.setProgress(percent);updateProgressLabel.setText("Загружено: "+percent+"%");}
        else updateProgressLabel.setText("Загрузка…");
    }
    void closeDownloadProgress(){if(updateProgressDialog!=null)updateProgressDialog.dismiss();}
    private void settings(){
        if(settingsDialog!=null && settingsDialog.isShowing())return;
        final Dialog dialog=new Dialog(this);settingsDialog=dialog;
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        renderSettings(dialog);
        dialog.setOnDismissListener(d->{if(settingsDialog==dialog)settingsDialog=null;});dialog.show();
        dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        android.util.DisplayMetrics metrics=getResources().getDisplayMetrics();
        dialog.getWindow().setLayout(Math.min(metrics.widthPixels-dp(24),dp(400)),Math.min(metrics.heightPixels-dp(80),dp(540)));
    }
    private Button groupButton(){
        Button button=new Button(this);
        button.setText(selectedGroup);
        button.setAllCaps(false);
        button.setLetterSpacing(0);
        button.setTextSize(16);
        button.setTextColor(blue);
        button.setTypeface(null,Typeface.BOLD);
        button.setMaxLines(1);button.setHorizontallyScrolling(false);
        button.setEllipsize(TextUtils.TruncateAt.END);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(dp(48));
        button.setPadding(dp(14),0,dp(10),0);
        button.setStateListAnimator(null);
        button.setBackgroundTintList(null);
        GradientDrawable fill=background(colors.teacherCard,12);
        fill.setStroke(dp(1),blue);
        button.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf((blue & 0x00FFFFFF)|0x33000000),fill,null));
        AppIcon arrow=new AppIcon(AppIcon.DOWN,blue);
        arrow.setBounds(0,0,dp(18),dp(18));
        button.setCompoundDrawablesRelative(null,null,arrow,null);
        button.setCompoundDrawablePadding(dp(6));
        button.setOnClickListener(v->showGroups(button));
        return button;
    }
    private void showGroups(Button button){
        List<String> names=GroupSettings.options(this);
        ListPopupWindow popup=new ListPopupWindow(this);
        popup.setAnchorView(button);
        popup.setModal(true);
        popup.setBackgroundDrawable(background(colors.surface,12));
        popup.setWidth(Math.min(((View)button.getParent()).getWidth(),Math.max(dp(180),button.getWidth())));
        popup.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,names){
            @Override public View getView(int position,View recycled,ViewGroup parent){
                String name=getItem(position);
                boolean current=selectedGroup.equals(name);
                TextView item=text(name,16,current?blue:ink,current);
                item.setMinHeight(dp(48));
                item.setPadding(dp(14),dp(8),dp(14),dp(8));
                if(current)item.setBackground(background(colors.teacherCard,10));
                return item;
            }
        });
        popup.setOnItemClickListener((parent,view,position,id)->{
            popup.dismiss();
            selectGroup(names.get(position));
            button.setText(selectedGroup);
        });
        popup.show();
        popup.setSelection(names.indexOf(selectedGroup));
    }
    private void renderSettings(Dialog dialog){
        LinearLayout panel=column();panel.setPadding(dp(20),dp(14),dp(20),dp(14));panel.setBackground(background(colors.background,20));
        LinearLayout heading=row();heading.addView(text("Настройки  ❄",21,ink,true),new LinearLayout.LayoutParams(0,dp(48),1));action(heading,"Закрыть",()->dialog.dismiss());panel.addView(heading);
        LinearLayout groupRow=row();
        groupRow.addView(text("Группа:",16,ink,true));
        LinearLayout.LayoutParams placement=new LinearLayout.LayoutParams(-2,-2);
        placement.setMarginStart(dp(12));
        groupRow.addView(groupButton(),placement);
        groupRow.setPadding(0,dp(4),0,dp(8));
        panel.addView(groupRow);
        panel.addView(text("Тема",16,ink,true));
        RadioGroup choices=new RadioGroup(this);choices.setOrientation(1);
        String[] labels={"Авто","Тёмная","Светлая"},modes={"auto","dark","light"};
        String chosen=AppAppearance.mode(this);int checked=0;
        for(int i=0;i<3;i++){
            RadioButton option=new RadioButton(this);option.setId(300+i);option.setText(labels[i]);option.setTextSize(16);option.setTextColor(ink);tintRadio(option);choices.addView(option,new RadioGroup.LayoutParams(-1,dp(48)));
            if(modes[i].equals(chosen))checked=i;
        }
        choices.check(300+checked);panel.addView(choices);
        choices.setOnCheckedChangeListener((group,id)->{
            String mode=modes[id-300];if(mode.equals(AppAppearance.mode(this)))return;
            AppAppearance.setMode(this,mode);
            AppColors next=AppAppearance.colors(this);
            if(next.dark==colors.dark)return;
            colors=next;setTheme(getResources().getIdentifier(colors.dark?"AppThemeDark":"AppTheme","style",getPackageName()));
            applyPalette();buildContent();renderSettings(dialog);
        });
        action(panel,"Проверить обновления",()->{dialog.dismiss();AppUpdates.check(this,true);});
        panel.addView(new View(this),new LinearLayout.LayoutParams(-1,0,1));
        String versionName;
        try{versionName=getPackageManager().getPackageInfo(getPackageName(),0).versionName;}catch(android.content.pm.PackageManager.NameNotFoundException e){versionName="—";}
        TextView version=text("Версия "+versionName,13,muted,false);version.setGravity(Gravity.CENTER);panel.addView(version,new LinearLayout.LayoutParams(-1,dp(28)));
        TextView author=text("разработчик - expat",14,muted,false);author.setGravity(Gravity.CENTER);panel.addView(author,new LinearLayout.LayoutParams(-1,dp(32)));
        TextView contact=text("Telegram разработчика",15,blue,true);contact.setGravity(Gravity.CENTER);contact.setFocusable(true);contact.setOnClickListener(v->open(DEVELOPER_TELEGRAM));contact.setContentDescription("Telegram разработчика: @"+DEVELOPER_TELEGRAM_USERNAME);panel.addView(contact,new LinearLayout.LayoutParams(-1,dp(48)));
        ScrollView scroll=new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(panel);
        dialog.setContentView(scroll);
    }
    @Override protected void onSaveInstanceState(Bundle out){out.putBoolean("showSettings",settingsDialog!=null && settingsDialog.isShowing());if(stripStart!=null)out.putString("stripStart",stripStart.toString());out.putString("teacherId",selectedTeacherId);out.putString("teacherQuery",teacherQuery);rememberTeacherListPosition();out.putInt("teacherListPosition",teacherListPosition);out.putInt("teacherListOffset",teacherListOffset);out.putString("teacherDay",teacherDay.toString());if(teacherStrip!=null)out.putString("teacherStrip",teacherStrip.toString());out.putString("selectedDay",selectedDay.toString());out.putInt("selectedTab",selectedTab);super.onSaveInstanceState(out);}
    @Override public void onDestroy(){closeUpdateCheckProgress();clearSyncNotice();io.shutdownNow();teacherIo.shutdownNow();teacherLoads.close();imageIo.shutdownNow();if(settingsDialog!=null)settingsDialog.dismiss();super.onDestroy();}
}
