package ru.mkeiit.schedule;

import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.concurrent.locks.ReentrantLock;

/** Serialize work for one address without tying up a cancelled worker behind a network read. */
final class KeyedLocks {
    // At most one slot per concurrent worker, independent of the number of URLs.
    // Reuse idle locks during a batch and release the key after its last user.
    private final ArrayList<Guard> slots=new ArrayList<>();

    final class Guard implements AutoCloseable {
        private String key;
        private final ReentrantLock lock=new ReentrantLock();
        private int users;
        private void leave(){
            synchronized(KeyedLocks.this){
                if(--users==0)key=null;
            }
        }
        @Override public void close(){
            lock.unlock();
            leave();
        }
    }

    private synchronized Guard reserve(String key){
        Guard slot=null;
        for(int i=0;i<slots.size();i++){
            Guard candidate=slots.get(i);
            if(key.equals(candidate.key)){slot=candidate;break;}
            if(candidate.key==null)slot=candidate;
        }
        if(slot==null){slot=new Guard();slots.add(slot);}
        // Count waiters too, so no second lock can appear while a caller is waking.
        slot.key=key;
        slot.users++;
        return slot;
    }

    Guard acquire(String key)throws InterruptedIOException{
        Guard guard=reserve(key);
        try{
            guard.lock.lockInterruptibly();
            return guard;
        }catch(InterruptedException e){
            guard.leave();
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        }
    }
}
