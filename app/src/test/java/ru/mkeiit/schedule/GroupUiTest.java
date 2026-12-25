package ru.mkeiit.schedule;
import android.app.*;
import android.view.*;
import android.widget.*;
import org.junit.*;
import org.robolectric.android.controller.ActivityController;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(sdk=31,qualifiers="w320dp-h640dp-mdpi")
public class GroupUiTest {
 static View find(View v,String label){
  if(label.equals(v.getContentDescription()) || (v instanceof TextView && label.equals(((TextView)v).getText().toString())))return v;
  if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++){View r=find(g.getChildAt(i),label);if(r!=null)return r;}}
  return null;
 }
 @Test public void light(){exercise("light");}
 @Test public void dark(){exercise("dark");}
 void exercise(String theme){
  Application app=RuntimeEnvironment.getApplication();
  AppAppearance.setMode(app,theme);
  String name="2П1,4 очень длинное название учебной группы для проверки";
  GroupSettings.saveCatalog(app,new java.util.LinkedHashSet<>(java.util.Arrays.asList("3СА2",name,"2П1,4")));
  ActivityController<MainActivity> ctl=Robolectric.buildActivity(MainActivity.class).create().start().visible();
  MainActivity a=ctl.get();
  find(a.getWindow().getDecorView(),"Настройки").performClick();
  View root=ShadowDialog.getLatestDialog().getWindow().getDecorView();
  Button b=(Button)find(root,"3СА2");
  assertNotNull(b.getCompoundDrawablesRelative()[2]);
  assertEquals(AppAppearance.colors(a).accent,b.getCurrentTextColor());
  b.performClick();
  ListPopupWindow list=ShadowListPopupWindow.getLatestListPopupWindow();
  assertTrue(list.isShowing());
  assertEquals(name,list.getListView().getItemAtPosition(1));
  list.performItemClick(1);
  assertFalse(list.isShowing());
  assertEquals(name,b.getText().toString());
  View row=(View)b.getParent();
  row.measure(View.MeasureSpec.makeMeasureSpec(256,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,0));
  row.layout(0,0,256,row.getMeasuredHeight());
  assertTrue(b.getRight()<=256);
  assertTrue(b.getLeft()>find(row,"Группа:").getRight());
  assertTrue(b.getLayout().getEllipsisCount(0)>0);
  assertEquals(name,GroupSettings.selected(app));
  ctl.stop().destroy();
  try {
   Class.forName("android.app.QueuedWork").getMethod("waitToFinish").invoke(null);
   java.io.File file=new java.io.File(app.getDataDir(),"shared_prefs/groups.xml");
   String xml=new String(java.nio.file.Files.readAllBytes(file.toPath()),java.nio.charset.StandardCharsets.UTF_8);
   assertTrue(xml.contains("name=\"selected\">"+name+"<"));
  } catch(Exception e){throw new AssertionError(e);}
  ActivityController<MainActivity> next=Robolectric.buildActivity(MainActivity.class).create();
  assertNotNull(find(next.get().getWindow().getDecorView(),name));
  next.destroy();
 }
}
