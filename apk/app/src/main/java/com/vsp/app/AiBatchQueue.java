package com.vsp.app;

import java.util.ArrayList;
import java.util.List;

 
                                                        
                                        
 
public class AiBatchQueue {

    public static final String STATUS_QUEUED = "queued";
    public static final String STATUS_RUNNING = "running";
    public static final String STATUS_DONE = "done";
    public static final String STATUS_ERROR = "error";
    public static final String STATUS_CANCELLED = "cancelled";

    public static final String ACTION_TRANSCRIBE = "transcribe";
    public static final String ACTION_SUMMARIZE = "summarize";
    public static final String ACTION_CHAPTERS = "chapters";

    public static class Job {
        public final String id;
        public String path;
        public String title;
        public String action;
        public String targetLang = "zh-CN";
        public boolean bilingual = false;
        public String bilingualOrder = "original";
        public boolean forceRegenerate = false;
        public String status = STATUS_QUEUED;
        public String requestId = "";
        public String error = "";
        public String resultJson = "";
        public boolean cancelRequested = false;

        Job(String id, String path, String title, String action) {
            this.id = id;
            this.path = path;
            this.title = title;
            this.action = action;
        }

        public boolean isActive() {
            return STATUS_QUEUED.equals(status) || STATUS_RUNNING.equals(status);
        }

        public boolean isFinished() {
            return STATUS_DONE.equals(status) || STATUS_ERROR.equals(status)
                    || STATUS_CANCELLED.equals(status);
        }
    }

    private final List<Job> jobs = new ArrayList<>();
    private int seq = 0;
    private Job current = null;

    public static boolean isSupportedAction(String action) {
        return ACTION_TRANSCRIBE.equals(action) || ACTION_SUMMARIZE.equals(action)
                || ACTION_CHAPTERS.equals(action);
    }

    public synchronized Job addJob(String path, String title, String action) {
        return addJob(path, title, action, false, "original", false);
    }

    public synchronized Job addJob(String path, String title, String action,
                                   boolean forceRegenerate, String order,
                                   boolean bilingual) {
        if (path == null || path.trim().isEmpty()) return null;
        if (!isSupportedAction(action)) return null;
        String cleanPath = path.trim();
        String cleanTitle = title == null ? "" : title.trim();
        if (cleanTitle.isEmpty()) {
            int slash = Math.max(cleanPath.lastIndexOf('/'), cleanPath.lastIndexOf('\\'));
            cleanTitle = slash >= 0 ? cleanPath.substring(slash + 1) : cleanPath;
        }
        Job j = new Job("aiq-" + (++seq), cleanPath, cleanTitle, action);
        j.forceRegenerate = forceRegenerate;
        j.bilingual = bilingual;
        j.bilingualOrder = "translation".equalsIgnoreCase(order) ? "translation" : "original";
        jobs.add(j);
        return j;
    }

    public synchronized List<Job> jobs() {
        return new ArrayList<>(jobs);
    }

    public synchronized int size() {
        return jobs.size();
    }

                                            
    public synchronized Job nextQueued() {
        if (current != null) return null;
        for (Job j : jobs) {
            if (STATUS_QUEUED.equals(j.status)) {
                j.status = STATUS_RUNNING;
                j.cancelRequested = false;
                current = j;
                return j;
            }
        }
        return null;
    }

    public synchronized Job currentJob() {
        return current;
    }

    public synchronized void markDone(Job job, String resultJson) {
        if (job == null) return;
        if (job.cancelRequested) {
            markCancelled(job);
            return;
        }
        job.status = STATUS_DONE;
        job.resultJson = resultJson == null ? "" : resultJson;
        job.error = "";
        if (current == job) current = null;
    }

    public synchronized void markError(Job job, String error) {
        if (job == null) return;
        if (job.cancelRequested) {
            markCancelled(job);
            return;
        }
        job.status = STATUS_ERROR;
        job.error = error == null ? "" : error;
        if (current == job) current = null;
    }

    public synchronized void markCancelled(Job job) {
        if (job == null) return;
        job.status = STATUS_CANCELLED;
        job.error = "";
        job.cancelRequested = false;
        if (current == job) current = null;
    }

                                             
    public synchronized boolean cancelQueued(Job job) {
        if (job == null) return false;
        if (STATUS_QUEUED.equals(job.status)) {
            job.status = STATUS_CANCELLED;
            return true;
        }
        return false;
    }

    public synchronized boolean requestCancelCurrent() {
        if (current == null) return false;
        if (!STATUS_RUNNING.equals(current.status)) return false;
        current.cancelRequested = true;
        return true;
    }

                          
    public synchronized int retryFailed() {
        int count = 0;
        for (Job j : jobs) {
            if (STATUS_ERROR.equals(j.status)) {
                resetForRetry(j);
                count++;
            }
        }
        return count;
    }

                                 
    public synchronized boolean retryJob(Job job) {
        if (job == null) return false;
        if (STATUS_ERROR.equals(job.status) || STATUS_CANCELLED.equals(job.status)) {
            resetForRetry(job);
            return true;
        }
        return false;
    }

    private void resetForRetry(Job j) {
        j.status = STATUS_QUEUED;
        j.error = "";
        j.resultJson = "";
        j.requestId = "";
        j.cancelRequested = false;
    }

                             
    public synchronized int clearFinished() {
        int before = jobs.size();
        List<Job> keep = new ArrayList<>();
        for (Job j : jobs) {
            if (j.isFinished() && j != current) continue;
            keep.add(j);
        }
        jobs.clear();
        jobs.addAll(keep);
        return before - jobs.size();
    }

    public synchronized boolean remove(Job job) {
        if (job == null || job == current) return false;
        return jobs.remove(job);
    }

                                                       
    public synchronized int[] stats() {
        int[] s = new int[5];
        for (Job j : jobs) {
            int idx;
            switch (j.status == null ? "" : j.status) {
                case STATUS_QUEUED: idx = 0; break;
                case STATUS_RUNNING: idx = 1; break;
                case STATUS_DONE: idx = 2; break;
                case STATUS_ERROR: idx = 3; break;
                case STATUS_CANCELLED: idx = 4; break;
                default: idx = 0; break;
            }
            s[idx]++;
        }
        return s;
    }

    public synchronized void clear() {
        jobs.clear();
        current = null;
        seq = 0;
    }
}
