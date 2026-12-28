package ru.mkeiit.schedule;

import android.content.Context;
import java.io.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Subscribers may leave individually. Only the last cancellation interrupts a refresh. */
final class RefreshCoordinator {
    private static final Map<List<?>,Flight> flights=new HashMap<>();
    static final class Listeners {
        volatile TeacherRepository.Selection selection;
        final List<Consumer<Repository.Snapshot>> groups=new CopyOnWriteArrayList<>();
        final List<Consumer<Teachers.State>> teachers=new CopyOnWriteArrayList<>();
        // Check at delivery time. A screen can join a background job or leave
        // it midway. Publishing an unused snapshot forces the next writer to copy it.
        void group(Repository.Snapshot current){
            if(groups.isEmpty())return;
            Repository.Snapshot snapshot=Repository.copy(current);
            for(Consumer<Repository.Snapshot> listener:groups)listener.accept(snapshot);
        }
        void teachers(Context context){
            if(teachers.isEmpty())return;
            Teachers.State snapshot=TeacherRepository.read(context);
            for(Consumer<Teachers.State> listener:teachers)listener.accept(snapshot);
        }
    }
    private static final class Flight {
        final Listeners listeners=new Listeners();
        Future<Repository.Snapshot> job;
        int subscribers;
        boolean manual;
    }
    static Repository.Snapshot run(Context c,String group,LocalDate day,Consumer<Repository.Snapshot> progress,
                                   Consumer<Teachers.State> teachers,boolean automatic)throws IOException{
        return run(c,group,day,progress,teachers,automatic,null);
    }
    static Repository.Snapshot run(Context c,String group,LocalDate day,Consumer<Repository.Snapshot> progress,
                                   Consumer<Teachers.State> teachers,boolean automatic,TeacherRepository.Selection selection)throws IOException{
        LocalDate monday=LocalDate.now(ZoneId.of("Europe/Moscow")).with(DayOfWeek.MONDAY);
        LocalDate past=day!=null && day.isBefore(monday)?day.with(DayOfWeek.MONDAY):null;
        List<?> key=Arrays.asList(c.getFilesDir(),group,past);
        Flight flight;
        synchronized(flights){
            flight=flights.computeIfAbsent(key,k->new Flight());
            if(!automatic)flight.manual=true;
            if(selection!=null)flight.listeners.selection=selection;
            flight.subscribers++;
            if(progress!=null)flight.listeners.groups.add(progress);
            if(teachers!=null)flight.listeners.teachers.add(teachers);
            if(flight.job==null){
                flight.job=Workers.refresh.submit(()->{
                    try{
                        Repository.Coverage checked=new Repository.Coverage();
                        while(true){
                            boolean full;
                            synchronized(flights){full=flight.manual;}
                            Repository.Snapshot result=Repository.doRefresh(c,group,day,flight.listeners,!full,checked);
                            // A manual subscriber may have joined after the automatic job skipped
                            // fresh indexes. Validate only the missing pieces before returning.
                            synchronized(flights){
                                if(full || !flight.manual){flights.remove(key,flight);return result;}
                            }
                        }
                    }finally{synchronized(flights){flights.remove(key,flight);}}
                });
            }
        }
        try{return Repository.await(flight.job);}
        finally{
            synchronized(flights){
                flight.listeners.groups.remove(progress);flight.listeners.teachers.remove(teachers);
                if(--flight.subscribers==0){
                    flights.remove(key,flight);
                    flight.job.cancel(true);
                }
            }
        }
    }
}
