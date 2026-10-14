package cn.zhishen.contracts;

import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReviewWorkerTest {
    ReviewRuntimeSettings settings(boolean enabled){return new ReviewRuntimeSettings(true,enabled,Duration.ofSeconds(1),Duration.ofSeconds(90),1,20,200000);}
    @Test void scannerResumesAfterDatabaseFailureWithoutDispatchDuringOutage()throws Exception {
        var reviews=mock(ReviewApplicationService.class);var ops=mock(ReviewOperations.class);
        when(reviews.publicConfiguration()).thenReturn(Map.of("processing","async"));
        doThrow(new IllegalStateException("private driver details")).doNothing().when(reviews).recoverExpiredLeases();
        var invoked=new CountDownLatch(1);doAnswer(i->{invoked.countDown();return false;}).when(reviews).processNext(anyString());
        var worker=new ReviewWorker(reviews,settings(true),ops);
        try {
            worker.tick();verify(reviews,never()).processNext(anyString());
            verify(ops).heartbeat(anyString(),eq(0),eq(1),eq(false),eq(1),eq("WORKER_TICK_FAILED"),any());
            worker.tick();assertTrue(invoked.await(2,TimeUnit.SECONDS));
            verify(ops).heartbeat(anyString(),eq(0),eq(1),eq(true),eq(0),eq("WORKER_TICK_FAILED"),any());
        }finally{worker.close();}
    }
    @Test void disabledOrSynchronousWorkerDoesNotAdvertiseConsumerHealth(){
        var reviews=mock(ReviewApplicationService.class);var ops=mock(ReviewOperations.class);
        var disabled=new ReviewWorker(reviews,settings(false),ops);
        try{disabled.tick();verifyNoInteractions(reviews,ops);}finally{disabled.close();}
        when(reviews.publicConfiguration()).thenReturn(Map.of("processing","sync"));
        var sync=new ReviewWorker(reviews,settings(true),ops);
        try{sync.tick();verify(reviews,never()).recoverExpiredLeases();verifyNoInteractions(ops);}finally{sync.close();}
    }
    @Test void invalidAlertThresholdsFailFast(){
        var db=mock(Db.class);
        assertThrows(IllegalArgumentException.class,()->new ReviewOperations(db,settings(true),Duration.ofSeconds(2),Duration.ofSeconds(60),Duration.ofMinutes(15),3));
        assertThrows(IllegalArgumentException.class,()->new ReviewOperations(db,settings(true),Duration.ofSeconds(30),Duration.ZERO,Duration.ofMinutes(15),3));
    }
}
