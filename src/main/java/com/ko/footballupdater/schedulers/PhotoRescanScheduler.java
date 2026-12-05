package com.ko.footballupdater.schedulers;

import com.ko.footballupdater.services.PhotoRescanService;
import com.ko.footballupdater.utils.OpenEntityManagerRunner;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Searches pending drafts again for photos the clubs posted after the draft was made.
 * Disabled by default, set scheduler.photoRescan.cron (SCHEDULER_PHOTO_RESCAN_CRON) to enable.
 */
@Slf4j
@Component
public class PhotoRescanScheduler {

    @Autowired
    private PhotoRescanService photoRescanService;

    @Autowired
    private OpenEntityManagerRunner openEntityManagerRunner;

    @Scheduled(cron = "${scheduler.photoRescan.cron:-}", zone = "${scheduler.zone:UTC}")
    public void rescanPendingDrafts() {
        try {
            PhotoRescanService.RunSummary summary = openEntityManagerRunner.run(photoRescanService::rescanPending);
            log.atInfo().setMessage("Scheduled photo search finished")
                    .addKeyValue("searched", summary.searched())
                    .addKeyValue("upgraded", summary.upgraded())
                    .addKeyValue("failed", summary.failed()).log();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.atError().setMessage("Scheduled photo search interrupted").setCause(ex).log();
        } catch (Exception ex) {
            log.atError().setMessage("Scheduled photo search failed").setCause(ex).log();
        }
    }
}
