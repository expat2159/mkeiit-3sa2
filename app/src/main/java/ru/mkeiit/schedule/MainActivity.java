package ru.mkeiit.schedule;

import android.app.*;
import android.os.Bundle;
import android.content.*;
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
    private final ExecutorService io=Workers.pool(1);
    private Repository.Snapshot data=new Repository.Snapshot();
    private final ExecutorService teacherIo=Workers.pool(1);
    private final LatestTeacherLoad teacherLoads=new LatestTeacherLoad();
    private final ExecutorService imageIo=Workers.pool(1);
    private Teachers.State teacherData=new Teachers.State();
    private String selectedTeacherId,teacherQuery="",teacherProblem="";
    private Clock calendarClock=Clock.system(ZoneId.of("Europe/Moscow"));
    private final android.os.Handler calendarHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable midnight=this::onMidnight;
    private LocalDate teacherDay=today(),teacherStrip;
    private ListView teacherList;
    private int teacherListPosition,teacherListOffset;
    private long teacherRequest;
    private boolean teacherLoading,teacherCacheLoaded,groupCacheLoaded,restoreTeacherPending;

    private ScrollView root;
    private LinearLayout content,tabs,dateControls;
    private int sideWidth;
    private int renderedTab=-1;
    private String renderedTeacher;
    private TextView dateLabel,monthLabel,teacherTitle;
    private DayStrip ribbon;
    private LessonTable table;
    private final Map<LocalDate,Timetable.Week> days=new HashMap<>();
    private static final DateTimeFormatter MONTH=DateTimeFormatter.ofPattern("LLLL yyyy",new Locale("ru"));
    private static final DateTimeFormatter DAY=DateTimeFormatter.ofPattern("EEEE, d MMMM",new Locale("ru"));
    private LocalDate stripStart;
    private RadioGroup groups;
    private TextView status,groupTitle;
    private String selectedGroup;
    private long groupGeneration;
    private ActivityRefresh runningRefresh;
    private Button refresh;
    private int subgroup,selectedTab;
    private LocalDate selectedDay=teacherDay;
    private boolean busy,resumed;
    private long groupRevision;
    private String syncNotice="";
    private final Runnable clearNotice=()->{syncNotice="";renderStatus();};
    private String error="";
    private BellBitmap bellsBitmap;
    private BellPanel bellPanel;
    private Bells.Image bitmapSource,decodingSource;
    private int ink,muted,blue;
    private AppColors colors;
    private Dialog settingsDialog;
    private ListPopupWindow groupPopup;
    private final List<Dialog> transientDialogs=new ArrayList<>();
    private void showTransient(Dialog dialog){
        dialog.setOnDismissListener(ignored->transientDialogs.remove(dialog));
        dialog.show();
        transientDialogs.add(dialog);
    }
    private static final String DEVELOPER_TELEGRAM_USERNAME="endlessfacepalmss";
    private static final String DEVELOPER_TELEGRAM="https://t.me/"+DEVELOPER_TELEGRAM_USERNAME;
    private static final Locale RU=new Locale("ru");
    private static final DateTimeFormatter CHECKED_AT=DateTimeFormatter.ofPattern("dd.MM HH:mm",RU);
    private LocalDate labelToday;
    private int dp(float n){return (int)(getResources().getDisplayMetrics().density*n+.5f);}
    private LocalDate today(){return LocalDate.now(calendarClock);}
    private void onMidnight(){
        refreshToday();
        if(resumed && today().getDayOfWeek()==DayOfWeek.MONDAY)scheduleHistoryCleanup();
    }
    private void refreshToday(){
        if(!resumed)return;
        ZonedDateTime now=ZonedDateTime.now(calendarClock);
        LocalDate current=now.toLocalDate();
        if(ribbon!=null && !current.equals(labelToday))setDateLabel(selectedTab==1?teacherDay:selectedDay,current);
        // One foreground callback, no ticking timer or wake-up while the app is in the background.
        long boundary=current.plusDays(1).atStartOfDay(now.getZone()).toInstant().toEpochMilli();
        calendarHandler.postDelayed(midnight,boundary-now.toInstant().toEpochMilli());
    }
    @Override public void onCreate(Bundle state){
        colors=AppAppearance.colors(this);
        setTheme(colors.dark?R.style.AppThemeDark:R.style.AppTheme);
        super.onCreate(state);
        applyPalette();
        selectedGroup=GroupSettings.selected(this);
        subgroup=getPreferences(0).getInt("subgroup",0);
        if(state!=null){selectedDay=LocalDate.parse(state.getString("selectedDay",today().toString()));selectedTab=state.getInt("selectedTab",0);if(state.containsKey("stripStart"))stripStart=LocalDate.parse(state.getString("stripStart"));}
        if(state!=null){selectedTeacherId=state.getString("teacherId");teacherQuery=state.getString("teacherQuery","");teacherListPosition=state.getInt("teacherListPosition",0);teacherListOffset=state.getInt("teacherListOffset",0);teacherDay=LocalDate.parse(state.getString("teacherDay",today().toString()));if(state.containsKey("teacherStrip"))teacherStrip=LocalDate.parse(state.getString("teacherStrip"));}
        Object pending=getLastNonConfigurationInstance();
        if(pending instanceof ActivityRefresh){
            ActivityRefresh task=(ActivityRefresh)pending;
            if(selectedGroup.equals(task.group)){runningRefresh=task;busy=true;}
            else task.cancel();
        }
        buildContent();DailyJob.schedule(this);
        if(runningRefresh!=null)runningRefresh.attach(this);
        if(state!=null && state.getBoolean("showSettings",false))root.post(()->{if(!isDestroyed())settings();});
        restoreTeacherPending=selectedTeacherId!=null;
    }
    private void tintRadio(RadioButton button){
        button.setButtonTintList(new android.content.res.ColorStateList(new int[][]{new int[]{android.R.attr.state_checked},new int[]{}},new int[]{blue,muted}));
    }
    private void applyPalette(){
        ink=colors.text;muted=colors.muted;blue=colors.accent;
        getWindow().setStatusBarColor(colors.background);getWindow().setNavigationBarColor(colors.background);
        WindowInsetsController controller=getWindow().getDecorView().getWindowInsetsController();
        int flags=WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS|WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        if(controller!=null)controller.setSystemBarsAppearance(colors.dark?0:flags,flags);
    }
    private void buildContent(){
        rememberTeacherListPosition();
        renderedTab=-1;table=null;
        // Keep weighted rows at full-screen height normally. In a short split-screen
        // window let the whole page scroll instead of shrinking lesson rows to zero.
        root=new ScrollView(this){
            @Override protected void measureChildWithMargins(View child,int widthSpec,int widthUsed,int heightSpec,int heightUsed){
                int width=getChildMeasureSpec(widthSpec,getPaddingLeft()+getPaddingRight()+widthUsed,LayoutParams.MATCH_PARENT);
                int available=MeasureSpec.getSize(heightSpec)-getPaddingTop()-getPaddingBottom()-heightUsed;
                child.measure(width,MeasureSpec.makeMeasureSpec(Math.max(available,minimumPageHeight(width)),MeasureSpec.EXACTLY));
            }
        };
        root.setPadding(dp(12),dp(8),dp(12),dp(4));root.setBackgroundColor(colors.background);
        android.content.res.Configuration config=getResources().getConfiguration();
        // A short, wide window has room for a phone-sized calendar beside the
        // table. Narrow windows keep a single scrollable column.
        sideWidth=config.screenWidthDp>=600 && config.screenHeightDp<600
            ?dp(Math.max(296,Math.min(360,(config.screenWidthDp-36)/2))):0;
        LinearLayout page=column();
        LinearLayout columns=sideWidth>0?row():page;
        if(sideWidth>0)columns.addView(page,new LinearLayout.LayoutParams(sideWidth,-1));
        root.addView(columns,new ScrollView.LayoutParams(-1,-2));
        root.setOnApplyWindowInsetsListener((v,insets)->{
            android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
            v.setPadding(dp(12)+bars.left,dp(8)+bars.top,dp(12)+bars.right,dp(4)+bars.bottom);
            return insets;
        });
        LinearLayout header=seasonalHeader(false);
        groupTitle=text(selectedGroup,19,0xFFFFFFFF,true);groupTitle.setMaxLines(1);groupTitle.setHorizontallyScrolling(false);groupTitle.setEllipsize(TextUtils.TruncateAt.END);header.addView(groupTitle,new LinearLayout.LayoutParams(0,dp(44),1));
        refresh=action(header,"Обновить",()->update());refresh.setEnabled(!busy);
        action(header,"⋮",()->settings()).setContentDescription("Настройки");page.addView(header);
        status=text("Загрузка…",11,muted,false);status.setMaxLines(2);page.addView(status);
        tabs=row();page.addView(tabs);
        groups=new RadioGroup(this);groups.setOrientation(LinearLayout.HORIZONTAL);
        String[] names={"Все","Подгр. 1","Подгр. 2"};
        for(int i=0;i<3;i++){
            RadioButton b=new RadioButton(this);b.setId(100+i);b.setText(names[i]);b.setTextSize(13);b.setTextColor(ink);tintRadio(b);b.setPadding(0,0,0,0);
            groups.addView(b,new RadioGroup.LayoutParams(0,dp(40),1));
        }
        groups.check(100+subgroup);page.addView(groups);
        groups.setOnCheckedChangeListener((g,id)->{subgroup=id-100;getPreferences(0).edit().putInt("subgroup",subgroup).apply();render();});
        content=column();
        if(sideWidth>0){
            dateControls=column();
            page.addView(dateControls);
            LinearLayout.LayoutParams pane=new LinearLayout.LayoutParams(0,-1,1);
            pane.setMarginStart(dp(12));
            columns.addView(content,pane);
        }else{
            dateControls=content;
            page.addView(content,new LinearLayout.LayoutParams(-1,0,1));
        }
        setContentView(root);
        render();if(busy)setStatus("Проверяем изменения…");
    }
    private LinearLayout seasonalHeader(boolean teacher){
        LinearLayout header=row();header.setBackground(new WinterHeader());
        if(sideWidth==0)header.setPadding(dp(49),dp(18),dp(6),dp(14));
        else{
            int space=teacher?0:dp(6);
            header.setPadding(dp(teacher?30:37),space,dp(6),space);
        }
        return header;
    }
    private int minimumPageHeight(int widthSpec){
        // The status can wrap to two lines. Reserve the actual height so a
        // short message leaves the last classroom visible in portrait.
        if(sideWidth>0)widthSpec=View.MeasureSpec.makeMeasureSpec(sideWidth,View.MeasureSpec.EXACTLY);
        status.measure(widthSpec,View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
        int fixed=dp((sideWidth>0?60:80)+48)+status.getMeasuredHeight();
        if(sideWidth>0){
            if(table==null)return Math.max(fixed,dp(180));
            int controls=fixed+dp((selectedTab==0?40:48)+48+52);
            return Math.max(controls,dp(30)+table.minimumTableHeight());
        }
        if(table==null)return fixed+dp(112);
        return fixed+dp((selectedTab==0?40:80)+48+52+30)+table.minimumTableHeight();
    }
    private boolean needsUpdate(){return data.due() || (data.retryAt==0 && teacherCacheLoaded && teacherData.entries.isEmpty());}
    private void maybeUpdate(boolean checkVersion){
        if(!resumed)return;
        boolean schedule=!busy && groupCacheLoaded && needsUpdate();
        if(!schedule && !checkVersion)return;
        teacherIo.execute(()->{
            if(checkVersion)CachedNetwork.cache(this); // Migrate old files even when offline.
            boolean version=checkVersion && AppUpdates.due(getSharedPreferences("updates",0),System.currentTimeMillis());
            if((!version && !schedule) || !online())return;
            runOnUiThread(()->{
                if(!resumed || isDestroyed())return;
                if(version)AppUpdates.check(this,false);
                if(schedule && !busy && groupCacheLoaded && needsUpdate())update(true);
            });
        });
    }
    private boolean online(){
        android.net.ConnectivityManager cm=getSystemService(android.net.ConnectivityManager.class);
        return cm!=null && cm.getActiveNetwork()!=null;
    }
    private void scheduleHistoryCleanup(){
        Context app=getApplicationContext();
        LocalDate date=today();
        Workers.refresh.execute(()->{
            try{
                if(ScheduleStore.get(app).pruneHistory(date))runOnUiThread(()->{
                    if(resumed && !isDestroyed())loadGroupCache(false);
                });
            }catch(java.io.IOException|RuntimeException e){
                android.util.Log.w("Schedule","History cleanup deferred",e);
            }
        });
    }
    @Override protected void onResume(){
        super.onResume();resumed=true;updateProgressHidden=false;
        AppUpdates.resume(this);
        if(content!=null){
            refreshToday();
            // Both cache reads share a serial executor. Decide what is due
            // once both results are visible and share one connectivity query.
            loadGroupCache(false);
            // Enqueue before a manual refresh can request an older week. A rotation
            // then sees the same weekly marker instead of pruning that fresh result.
            scheduleHistoryCleanup();
            String visibleTeacher=selectedTeacherId;
            teacherIo.submit(()->{
                Teachers.State cached=TeacherRepository.read(this,visibleTeacher);
                runOnUiThread(()->{if(isDestroyed())return;teacherCacheLoaded=true;
                    if(acceptTeachers(cached))render();else if(selectedTab==1)renderStatus();
                    if(restoreTeacherPending && selectedTeacherId!=null){restoreTeacherPending=false;loadTeacher(selectedTeacherId);}
                    maybeUpdate(true);});
            });
        }
    }
    private void selectGroup(String group){
        if(group.equals(selectedGroup))return;
        GroupSettings.select(this,group);
        selectedGroup=group;
        groupGeneration++;
        if(runningRefresh!=null){runningRefresh.cancel();runningRefresh=null;}
        busy=false;
        refresh.setEnabled(true);
        groupTitle.setText(group);
        groupCacheLoaded=false;
        data=new Repository.Snapshot();days.clear();
        error="";
        clearSyncNotice();
        render();
        loadGroupCache();
    }
    private void loadGroupCache(){loadGroupCache(true);}
    private void loadGroupCache(boolean check){
        final String group=selectedGroup;
        final long generation=groupGeneration,readingRevision=groupRevision;
        teacherIo.submit(()->{
            Repository.Snapshot cached=Repository.read(this,group);
            runOnUiThread(()->{
                if(isDestroyed() || generation!=groupGeneration || readingRevision!=groupRevision)return;
                boolean redraw=(!groupCacheLoaded || cached.checked>=data.checked || data.checked>System.currentTimeMillis())
                    && applyGroupSnapshot(cached);
                groupCacheLoaded=true;
                if(redraw)render();else renderStatus();
                if(check)maybeUpdate(false);
            });
        });
    }
    @Override protected void onPause(){
        resumed=false;calendarHandler.removeCallbacks(midnight);
        closeUpdateCheckProgress();AppUpdates.pause(this);
        if(!syncNotice.isEmpty()){clearSyncNotice();renderStatus();}
        super.onPause();
    }
    private void clearSyncNotice(){
        if(syncNotice.isEmpty())return;
        syncNotice="";if(status!=null)status.removeCallbacks(clearNotice);
    }
    private void showSyncNotice(String message){
        clearSyncNotice();if(!resumed || isDestroyed())return;
        syncNotice=message;renderStatus();status.postDelayed(clearNotice,3000);
    }
    private void update(){update(false);}
    private void update(boolean automatic){
        if(busy)return;clearSyncNotice();busy=true;error="";teacherProblem="";refresh.setEnabled(false);setStatus("Проверяем изменения…");
        if(teacherList!=null && teacherData.entries.isEmpty())renderTeachers();
        runningRefresh=new ActivityRefresh(this,io,selectedGroup,selectedDay,selectedTab==1?selectedTeacherId:null,teacherDay,automatic);
    }
    void groupProgress(Repository.Snapshot partial){
        setStatus("Расписание обновляется · проверяем остальные данные…");
        if(applyGroupSnapshot(partial))render();
    }
    void teacherProgress(Teachers.State teachers){
        teacherCacheLoaded=true;
        if(acceptTeachers(teachers))render();
    }
    void refreshFinished(Repository.Snapshot result,Teachers.State teachers,String message){
        runningRefresh=null;
        if(result!=null)GroupSettings.saveCatalog(this,result);
        busy=false;refresh.setEnabled(true);error=message;
        if(result==null)loadGroupCache(false);
        boolean redraw=acceptTeachers(teachers);
        if(result!=null)redraw=applyGroupSnapshot(result) || redraw;
        if(result!=null && result.syncMessage!=null)showSyncNotice(result.syncMessage);
        // The initially empty catalogue has a different message when checking ends.
        if(redraw || (selectedTab==1 && selectedTeacherId==null && teacherData.entries.isEmpty()))render();
        else renderStatus();
    }
    private boolean visibleDate(LocalDate date){
        return selectedDay.equals(date) || ribbon!=null && ribbon.displays(date);
    }
    private boolean updateDayIndex(List<Timetable.Week> next){
        if(data.weeks.equals(next))return false;
        boolean redraw=data.weeks.isEmpty()!=next.isEmpty();
        Set<Timetable.Week> removed=new HashSet<>(data.weeks);
        for(Timetable.Week week:next){
            if(removed.remove(week))continue;
            for(LocalDate date:week.days.keySet()){
                Timetable.Week old=days.put(date,week);
                if((old==null || old.days!=week.days) && visibleDate(date))redraw=true;
            }
        }
        for(Timetable.Week week:removed)for(LocalDate date:week.days.keySet()){
            if(days.remove(date,week) && visibleDate(date))redraw=true;
        }
        return redraw;
    }
    private boolean applyGroupSnapshot(Repository.Snapshot next){
        boolean redraw=updateDayIndex(next.weeks) && selectedTab==0;
        if(selectedTab==2){
            Bells.Image old=data.bells,fresh=next.bells;
            redraw=!sameBellImage(old,fresh) || !Objects.equals(data.bellsError,next.bellsError)
                || (old!=null && fresh!=null && (!Objects.equals(old.title,fresh.title) || bellsStale(old)!=bellsStale(fresh)
                    || (bitmapSource==old && bellsBitmap==null && old!=fresh)));
        }
        data=next;groupRevision++;groupCacheLoaded=true;
        return redraw;
    }

    private void setStatus(String value){
        if(!value.contentEquals(status.getText()))status.setText(value);
    }
    private void renderStatus(){
        if(status==null || busy)return;
        if(!error.isEmpty()){setStatus(error);return;}
        if(!syncNotice.isEmpty()){setStatus(syncNotice);return;}
        if(selectedTab==1){
            if(selectedTeacherId!=null){
                Teachers.Schedule schedule=teacherData.schedules.get(selectedTeacherId);
                String problem=!teacherProblem.isEmpty()?teacherProblem:teacherData.errors.get(selectedTeacherId);
                String checked=schedule==null?"Расписание ещё не загружено":schedule.checked==0?"Загружена часть расписания":checkedAt(schedule.checked);
                setStatus(teacherLoading?(schedule==null?"Загружаем расписание преподавателя…":checked+" · проверяем обновления…"):
                    problem!=null && !problem.isEmpty()?problem:checked+(schedule!=null && System.currentTimeMillis()-schedule.checked>=Repository.DAY?" · данные старше суток":""));
                return;
            }
            if(!teacherData.error.isEmpty()){setStatus(teacherData.error);return;}
        }
        String checked=data.checked==0?"Ещё не загружено":checkedAt(data.checked);
        setStatus(getString(data.checked>0 && System.currentTimeMillis()-data.checked>=Repository.DAY?R.string.check_stale:R.string.check_daily,checked));
    }
    private static String checkedAt(long time){
        return "Проверено "+CHECKED_AT.format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()));
    }
    private void render(){
        if(content==null)return;
        boolean switching=renderedTab!=selectedTab || (selectedTab==1 && !Objects.equals(renderedTeacher,selectedTeacherId));
        if(switching)root.scrollTo(0,0);
        if(switching){
            rememberTeacherListPosition();teacherList=null;bellPanel=null;
            content.removeAllViews();table=null;ribbon=null;
            if(dateControls!=content)dateControls.removeAllViews();
        }
        if(renderedTab!=selectedTab){
            String[] names={"Расписание","Преподаватели","Звонки"};
            for(int i=0;i<names.length;i++){
                TextView t;
                if(tabs.getChildCount()<=i){
                    final int tab=i;
                    t=text(names[i],i==1?12:15,blue,true);
                    t.setGravity(Gravity.CENTER);t.setMaxLines(1);t.setHorizontallyScrolling(false);
                    t.setAutoSizeTextTypeUniformWithConfiguration(9,i==1?12:15,1,android.util.TypedValue.COMPLEX_UNIT_SP);
                    t.setFocusable(true);
                    t.setOnClickListener(v->{if(selectedTab!=tab){selectedTab=tab;render();}});
                    LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(40),1);
                    lp.setMargins(0,dp(4),dp(4),dp(4));tabs.addView(t,lp);
                }else t=(TextView)tabs.getChildAt(i);
                t.setTextColor(selectedTab==i?colors.onAccent:blue);
                t.setBackground(background(selectedTab==i?blue:colors.surface,10));t.setSelected(selectedTab==i);
            }
        }
        renderedTab=selectedTab;renderedTeacher=selectedTeacherId;
        groups.setVisibility(selectedTab==0?View.VISIBLE:View.GONE);
        renderStatus();
        if(selectedTab==2){renderBells();return;}
        if(selectedTab==1){renderTeachers();return;}
        if(table==null)buildSchedule(false);
        bindDates(false);
        if(weekFor(selectedDay)==null){
            table.empty(data.weeks.isEmpty()?"Нажмите «Обновить», чтобы загрузить расписание "+selectedGroup+"."
                :"На эту дату нет загруженного расписания. Выберите день с точкой или обновите данные.",false);
            return;
        }
        List<Timetable.Lesson> lessons=lessonsFor(selectedDay);
        if(lessons.isEmpty())table.empty("Занятий нет"+(subgroup==0?"":" для подгруппы "+subgroup),true);
        else table.group(lessons,subgroup);
    }
    private Teachers.Schedule currentSchedule(){return teacherData.schedules.get(selectedTeacherId);}
    private DayStrip.DayState dayState(boolean teacher,LocalDate date){
        if(teacher){
            Teachers.Week week=Teachers.week(currentSchedule(),date);
            if(week==null)return DayStrip.DayState.UNKNOWN;
            return week.days.get(date).isEmpty()?DayStrip.DayState.EMPTY:DayStrip.DayState.LESSONS;
        }
        Timetable.Week week=weekFor(date);
        if(week==null)return DayStrip.DayState.UNKNOWN;
        for(Timetable.Lesson l:week.days.get(date))
            if(subgroup==0 || l.subgroup==0 || l.subgroup==subgroup)return DayStrip.DayState.LESSONS;
        return DayStrip.DayState.EMPTY;
    }
    private void buildSchedule(boolean teacher){
        LinearLayout nav=row();
        action(nav,"‹",()->moveWeek(teacher,-1)).setContentDescription(teacher?"Предыдущая неделя преподавателя":"Предыдущая неделя");
        monthLabel=text("",14,ink,true);monthLabel.setGravity(Gravity.CENTER);monthLabel.setFocusable(true);
        monthLabel.setOnClickListener(v->showCalendar(teacher?teacherDay:selectedDay,d->choose(teacher,d,null)));
        nav.addView(monthLabel,new LinearLayout.LayoutParams(0,dp(40),1));
        action(nav,"Сегодня",()->choose(teacher,today(),null));
        action(nav,"›",()->moveWeek(teacher,1)).setContentDescription(teacher?"Следующая неделя преподавателя":"Следующая неделя");
        dateControls.addView(nav);
        ribbon=new DayStrip(this,date->dayState(teacher,date));
        DayStrip original=ribbon;
        ribbon.setListener((date,first)->{if(ribbon==original)choose(teacher,date,first);});
        LinearLayout.LayoutParams layout=new LinearLayout.LayoutParams(-1,dp(44));layout.topMargin=dp(8);
        dateControls.addView(ribbon,layout);
        dateLabel=text("",15,ink,true);content.addView(dateLabel,new LinearLayout.LayoutParams(-1,dp(30)));
        table=new LessonTable(this,colors,teacher);content.addView(table,new LinearLayout.LayoutParams(-1,0,1));
    }
    private void choose(boolean teacher,LocalDate day,LocalDate first){
        boolean changed=!day.equals(teacher?teacherDay:selectedDay);
        if(teacher){teacherDay=day;teacherStrip=first;}else{selectedDay=day;stripStart=first;}
        if(changed)render();else bindDates(teacher,true);
    }
    private void moveWeek(boolean teacher,int delta){
        if(teacher)teacherStrip=teacherStrip.plusWeeks(delta);else stripStart=stripStart.plusWeeks(delta);
        bindDates(teacher,true);
    }
    private void bindDates(boolean teacher){
        bindDates(teacher,false);
    }
    private void bindDates(boolean teacher,boolean scrollOnly){
        LocalDate date=teacher?teacherDay:selectedDay;
        LocalDate start=teacher?teacherStrip:stripStart;
        if(start==null)start=date.with(DayOfWeek.MONDAY);
        if(teacher)teacherStrip=start;else stripStart=start;
        String month=start.plusDays(3).format(MONTH)+" ▾";
        if(!month.contentEquals(monthLabel.getText()))monthLabel.setText(month);
        ribbon.bind(start,date,scrollOnly);
        LocalDate current=today();
        if(!scrollOnly || !current.equals(labelToday))setDateLabel(date,current);
    }
    private void setDateLabel(LocalDate date,LocalDate current){
        labelToday=current;
        String label=(date.equals(labelToday)?"Сегодня · ":"")+date.format(DAY);
        if(!label.contentEquals(dateLabel.getText()))dateLabel.setText(label);
    }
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
        action(nav,"‹",()->{visible[0]=visible[0].minusMonths(1);draw[0].run();}).setContentDescription("Предыдущий месяц");
        TextView month=text("",16,ink,true);month.setGravity(Gravity.CENTER);nav.addView(month,new LinearLayout.LayoutParams(0,dp(48),1));
        action(nav,"›",()->{visible[0]=visible[0].plusMonths(1);draw[0].run();}).setContentDescription("Следующий месяц");
        LinearLayout weekdays=row();grid.addView(weekdays);
        for(String name:new String[]{"пн","вт","ср","чт","пт","сб","вс"}){
            TextView label=text(name,12,muted,true);label.setGravity(Gravity.CENTER);
            weekdays.addView(label,new LinearLayout.LayoutParams(0,dp(32),1));
        }
        TextView[] cells=new TextView[42];
        for(int week=0;week<6;week++){
            LinearLayout line=row();grid.addView(line);
            for(int col=0;col<7;col++){
                TextView cell=text("",16,ink,false);
                cells[week*7+col]=cell;cell.setGravity(Gravity.CENTER);cell.setIncludeFontPadding(false);
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(42),1);lp.setMargins(dp(1),dp(1),dp(1),dp(1));line.addView(cell,lp);
                cell.setOnClickListener(v->{chosen[0]=(LocalDate)v.getTag();draw[0].run();});
            }
        }
        DateTimeFormatter captionFormat=DateTimeFormatter.ofPattern("EEE, d MMMM yyyy",RU);
        DateTimeFormatter description=DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy",RU);
        draw[0]=()->{
            selection.setText(chosen[0].format(captionFormat));
            LocalDate today=today();
            int offset=visible[0].atDay(1).getDayOfWeek().getValue()-1;
            if(!visible[0].equals(month.getTag())){
                month.setTag(visible[0]);month.setText(visible[0].format(MONTH));
                List<LocalDate> dates=CalendarDates.cells(visible[0]);
                for(int i=0;i<cells.length;i++){
                    LocalDate day=i<dates.size()?dates.get(i):null;
                    TextView cell=cells[i];cell.setTag(day);cell.setVisibility(day==null?View.INVISIBLE:View.VISIBLE);
                    if(day==null)continue;
                    cell.setText(String.valueOf(day.getDayOfMonth()));cell.setFocusable(true);
                    cell.setContentDescription(day.format(description));
                    styleDate(cell,day.equals(chosen[0]),day.equals(today));
                }
            }else{
                LocalDate old=(LocalDate)selection.getTag();
                if(old!=null)styleDate(cells[offset+old.getDayOfMonth()-1],false,old.equals(today));
                styleDate(cells[offset+chosen[0].getDayOfMonth()-1],true,false);
            }
            selection.setTag(chosen[0]);
        };
        LinearLayout footer=row();panel.addView(footer);
        action(footer,"Сегодня",()->{chosen[0]=today();visible[0]=YearMonth.from(chosen[0]);draw[0].run();});
        footer.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));
        action(footer,"Отмена",()->dialog.dismiss());
        action(footer,"Выбрать",()->{dialog.dismiss();onSelect.accept(chosen[0]);});
        draw[0].run();dialog.setContentView(scroll);showTransient(dialog);
        dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        android.util.DisplayMetrics metrics=getResources().getDisplayMetrics();
        dialog.getWindow().setLayout(Math.min(metrics.widthPixels-dp(24),dp(400)),Math.min(metrics.heightPixels-dp(80),dp(540)));
    }

    private void styleDate(TextView cell,boolean selected,boolean today){
        GradientDrawable fill=background(selected?blue:colors.surface,12);
        if(today && !selected)fill.setStroke(dp(1),blue);
        cell.setTextColor(selected?colors.onAccent:ink);cell.setTypeface(null,selected?Typeface.BOLD:Typeface.NORMAL);
        cell.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x338EAEFF),fill,background(0xFFFFFFFF,12)));
        cell.setSelected(selected);
    }
    private boolean acceptTeachers(Teachers.State state){
        if(state==teacherData || state.revision<teacherData.revision)return false;
        Teachers.State old=teacherData;
        teacherData=state;
        if(selectedTab!=1)return false;
        if(selectedTeacherId==null)return !Objects.equals(old.error,state.error) || old.entries!=state.entries;
        Teachers.Schedule previous=old.schedules.get(selectedTeacherId),next=state.schedules.get(selectedTeacherId);
        Teachers.Entry oldEntry=old.entries.get(selectedTeacherId),entry=state.entries.get(selectedTeacherId);
        return (previous==null ? next!=null : next==null || !previous.weeks.equals(next.weeks))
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
        final LocalDate target=teacherDay;
        teacherLoads.submit(()->{
            Teachers.State cached=TeacherRepository.read(getApplicationContext(),id);
            boolean fresh=TeacherRepository.fresh(cached,id,System.currentTimeMillis());
            // The connectivity service may be busy. Display the offline result
            // immediately and skip the system call for a complete fresh schedule.
            runOnUiThread(()->{
                if(isDestroyed() || request!=teacherRequest)return;
                if(fresh)teacherLoading=false;
                if(acceptTeachers(cached))render();else if(fresh)renderStatus();
            });
            if(fresh || Thread.currentThread().isInterrupted())return;
            if(!online()){
                runOnUiThread(()->{
                    if(isDestroyed() || request!=teacherRequest)return;
                    teacherLoading=false;
                    if(selectedTab==1 && currentSchedule()==null)render();else renderStatus();
                });
                return;
            }
            Teachers.State loaded;String problem="";
            try{
                loaded=TeacherRepository.refreshOne(getApplicationContext(),id,false,target,false,partial->
                    runOnUiThread(()->{
                        if(!isDestroyed() && request==teacherRequest && acceptTeachers(partial))render();
                    }));
            }
            catch(Exception e){
                if(Thread.currentThread().isInterrupted())return;
                loaded=TeacherRepository.read(getApplicationContext());
                problem="Не удалось загрузить расписание. Проверьте интернет или нажмите «Обновить».";
            }
            final Teachers.State result=loaded;final String message=problem;
            runOnUiThread(()->{
                if(isDestroyed() || request!=teacherRequest || !id.equals(selectedTeacherId))return;
                boolean redraw=acceptTeachers(result);teacherLoading=false;teacherProblem=message;
                if(selectedTab==1 && (redraw || currentSchedule()==null))render();else renderStatus();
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
        if(teacherList!=null){
            ((TeacherListAdapter)teacherList.getAdapter()).refresh();
            return;
        }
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
        list.setAdapter(adapter);
        adapter.refresh();
        list.setOnItemClickListener((parent,card,position,id)->{
            ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(card.getWindowToken(),0);
            openTeacher(adapter.getItem(position).id);
        });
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
        private Map<String,Teachers.Entry> source;
        private final List<Teachers.Entry> entries=new ArrayList<>();
        private final List<String> names=new ArrayList<>();
        private final List<Teachers.Entry> matches=new ArrayList<>();
        TeacherListAdapter(TextView empty){this.empty=empty;}
        void refresh(){
            String message=teacherData.entries.isEmpty()?(busy?"Загружаем список преподавателей…":"Список ещё не загружен. Нажмите «Обновить»."):"Преподаватели не найдены";
            if(!message.contentEquals(empty.getText()))empty.setText(message);
            if(source==teacherData.entries)return;
            // A new name can be inserted above the viewport while typing.
            // Leave both the input connection and the first visible teacher in place.
            rememberTeacherListPosition();
            String anchor=teacherListPosition>0 && teacherListPosition<getCount()?getItem(teacherListPosition).id:null;
            source=teacherData.entries;
            entries.clear();entries.addAll(source.values());names.clear();
            for(Teachers.Entry entry:entries)names.add(searchKey(entry.name));
            filter(teacherQuery);
            if(anchor!=null)for(int i=0;i<getCount();i++){
                if(anchor.equals(getItem(i).id)){teacherListPosition=i;break;}
            }
            if(getCount()>0)teacherList.setSelectionFromTop(Math.min(teacherListPosition,getCount()-1),teacherListOffset);
        }
        void filter(String value){
            String query=searchKey(value.trim());
            matches.clear();
            for(int i=0;i<entries.size();i++)if(names.get(i).contains(query))matches.add(entries.get(i));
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
        if(table==null){
            LinearLayout header=seasonalHeader(true);
            action(header,"‹ К списку",this::backToTeachers);
            teacherTitle=text("",17,0xFFFFFFFF,true);teacherTitle.setMaxLines(2);
            header.addView(teacherTitle,new LinearLayout.LayoutParams(0,dp(44),1));dateControls.addView(header);
            buildSchedule(true);
        }
        String name=entry!=null?entry.name:schedule!=null && !schedule.weeks.isEmpty()?schedule.weeks.get(0).name:"Преподаватель";
        if(!name.contentEquals(teacherTitle.getText()))teacherTitle.setText(name);
        bindDates(true);
        Teachers.Week week=Teachers.week(schedule,teacherDay);
        if(week==null){
            table.empty(schedule==null?(teacherLoading?"Загружаем расписание…":"Нет сохранённого расписания. Для первой загрузки нужен интернет.")
                :"На эту дату нет загруженного расписания. Выберите отмеченный день или нажмите «Обновить».",false);return;
        }
        List<Teachers.Lesson> lessons=week.days.get(teacherDay);
        if(lessons.isEmpty())table.empty("Занятий нет",true);else table.teacher(lessons);
    }
    private static boolean sameBellImage(Bells.Image first,Bells.Image second){
        return first==second || (first!=null && second!=null &&
            (first.bytes!=null && first.bytes==second.bytes || (first.fingerprint!=null && first.fingerprint.equals(second.fingerprint))));
    }
    private static boolean bellsStale(Bells.Image image){return System.currentTimeMillis()-image.checked>=Repository.DAY;}
    private void decodeBells(Bells.Image source){
        if(sameBellImage(source,decodingSource))return;
        decodingSource=source;
        android.util.DisplayMetrics metrics=getResources().getDisplayMetrics();
        long pixels=(long)metrics.widthPixels*metrics.heightPixels;
        imageIo.execute(()->{
            ScheduleStore store=ScheduleStore.get(getApplicationContext());
            BellBitmap decoded=BellBitmap.load(store.image(source.fingerprint),pixels);
            if(decoded==null)store.failedImage(source);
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
        if(bellPanel==null)bellPanel=new BellPanel();
        Bells.Image bells=data.bells;
        boolean loading=bells!=null && (!sameBellImage(bitmapSource,bells) || (bellsBitmap==null && bitmapSource!=bells));
        bellPanel.show(bells,loading);
        if(loading)decodeBells(bells);
    }
    // Keep the zoom and the decoded region when only the title or the
    // freshness of the same offline original changes.
    private final class BellPanel {
        final TextView title=text("",14,ink,true);
        final TextView warning=text("Не удалось обновить звонки · сохранённый оригинал",11,muted,false);
        final TextView stale=text("Изображение старше суток",11,muted,false);
        final TextView message=text("",14,muted,false);
        final TextView hint=text("Два пальца — масштаб · нажатие — весь экран",11,muted,false);
        ZoomImageView image;
        BellBitmap shown;
        BellPanel(){
            title.setMaxLines(2);content.addView(title);content.addView(warning);content.addView(stale);
            content.addView(message);
            hint.setGravity(Gravity.CENTER);content.addView(hint,new LinearLayout.LayoutParams(-1,dp(24)));
        }
        void show(Bells.Image bells,boolean loading){
            title.setVisibility(bells==null?View.GONE:View.VISIBLE);
            if(bells!=null && !Objects.equals(title.getText(),bells.title))title.setText(bells.title);
            warning.setVisibility(bells!=null && data.bellsError!=null?View.VISIBLE:View.GONE);
            stale.setVisibility(bells!=null && bellsStale(bells)?View.VISIBLE:View.GONE);
            BellBitmap bitmap=bells==null || loading?null:bellsBitmap;
            message.setVisibility(bitmap==null?View.VISIBLE:View.GONE);
            hint.setVisibility(bitmap!=null?View.VISIBLE:View.GONE);
            if(bitmap==null)message.setText(bells==null?"Нажмите «Обновить» с включённым интернетом, чтобы загрузить звонки.":
                loading?"Загружаем изображение…":"Не удалось открыть изображение звонков.");
            if(shown==bitmap)return;
            if(image!=null){content.removeView(image);image=null;}
            shown=bitmap;
            if(bitmap==null)return;
            image=new ZoomImageView(MainActivity.this,bitmap,imageIo);image.setBackgroundColor(colors.surface);
            image.setContentDescription("Расписание звонков. Разведите два пальца для увеличения. Нажмите, чтобы открыть на весь экран.");
            image.setOnClickListener(v->fullscreenBells(bitmap));
            content.addView(image,content.indexOfChild(hint),new LinearLayout.LayoutParams(-1,0,1));
        }
    }
    private void fullscreenBells(BellBitmap bitmap){
        Dialog dialog=new Dialog(this,colors.dark?android.R.style.Theme_Material_NoActionBar_Fullscreen:android.R.style.Theme_Material_Light_NoActionBar_Fullscreen);
        LinearLayout box=column();box.setBackgroundColor(colors.surface);
        ZoomImageView image=new ZoomImageView(this,bitmap,imageIo);image.setContentDescription("Расписание звонков. Два пальца — масштаб, перетаскивание — перемещение.");box.addView(image,new LinearLayout.LayoutParams(-1,0,1));
        action(box,"Закрыть",()->dialog.dismiss());dialog.setContentView(box);showTransient(dialog);dialog.getWindow().setLayout(-1,-1);
    }
    private Timetable.Week weekFor(LocalDate day){return days.get(day);}
    private List<Timetable.Lesson> lessonsFor(LocalDate day){
        List<Timetable.Lesson> result=new ArrayList<>();Timetable.Week week=weekFor(day);
        if(week!=null)for(Timetable.Lesson l:week.days.get(day))if(subgroup==0||l.subgroup==0||l.subgroup==subgroup)result.add(l);return result;
    }
    private LinearLayout column(){LinearLayout v=new LinearLayout(this);v.setOrientation(LinearLayout.VERTICAL);return v;}
    private LinearLayout row(){LinearLayout v=new LinearLayout(this);v.setOrientation(LinearLayout.HORIZONTAL);v.setGravity(Gravity.CENTER_VERTICAL);return v;}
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
        dialog.setContentView(panel);showTransient(dialog);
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
    boolean updateProgressHidden;
    AppUpdates.Monitor downloadMonitor;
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
            dialog.setOnCancelListener(d->updateProgressHidden=true);
            dialog.setOnDismissListener(d->{
                if(updateProgressDialog==dialog){updateProgressDialog=null;updateProgressLabel=null;updateProgressBar=null;}
            });
            dialog.setContentView(panel);dialog.show();dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);dialog.getWindow().setLayout(Math.min(getResources().getDisplayMetrics().widthPixels-dp(24),dp(400)),WindowManager.LayoutParams.WRAP_CONTENT);
            updateProgressDialog=dialog;
        }
        boolean known=total>0;updateProgressBar.setIndeterminate(!known);
        if(known){int percent=(int)Math.min(100,Math.max(0,done*100.0/total));updateProgressBar.setProgress(percent);updateProgressLabel.setText(getString(R.string.downloaded_percent,percent));}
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
                TextView item=recycled instanceof TextView?(TextView)recycled:text("",16,ink,false);
                item.setText(name);item.setTextColor(current?blue:ink);
                item.setTypeface(null,current?Typeface.BOLD:Typeface.NORMAL);
                item.setMinHeight(dp(48));
                item.setPadding(dp(14),dp(8),dp(14),dp(8));
                item.setBackground(current?background(colors.teacherCard,10):null);
                return item;
            }
        });
        popup.setOnItemClickListener((parent,view,position,id)->{
            popup.dismiss();
            selectGroup(names.get(position));
            button.setText(selectedGroup);
        });
        popup.setOnDismissListener(()->{if(groupPopup==popup)groupPopup=null;});
        groupPopup=popup;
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
        RadioGroup choices=new RadioGroup(this);choices.setOrientation(LinearLayout.VERTICAL);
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
            colors=next;setTheme(colors.dark?R.style.AppThemeDark:R.style.AppTheme);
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
    @Override public void onTrimMemory(int level){
        super.onTrimMemory(level);
        if(selectedTab!=2 && level>=TRIM_MEMORY_RUNNING_LOW){
            decodingSource=null;bitmapSource=null;bellsBitmap=null;
        }
    }
    @Override public Object onRetainNonConfigurationInstance(){
        ActivityRefresh retained=runningRefresh;
        if(retained!=null){retained.detach();runningRefresh=null;}
        return retained;
    }
    @Override public void onDestroy(){
        closeUpdateCheckProgress();clearSyncNotice();
        if(runningRefresh!=null)runningRefresh.cancel();
        // Let an already retained subscription finish on the original executor.
        io.shutdown();teacherIo.shutdownNow();teacherLoads.close();imageIo.shutdownNow();
        // Each separate window must be removed before its activity token expires.
        while(!transientDialogs.isEmpty())transientDialogs.remove(transientDialogs.size()-1).dismiss();
        if(groupPopup!=null)groupPopup.dismiss();
        if(settingsDialog!=null)settingsDialog.dismiss();
        super.onDestroy();
    }
}
