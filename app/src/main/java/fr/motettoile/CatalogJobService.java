package fr.motettoile;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Lets Android choose a suitable time for periodic catalog downloads. */
public final class CatalogJobService extends JobService {
    private JobParameters active;

    @Override
    public boolean onStartJob(JobParameters parameters) {
        active = parameters;
        Catalog.get(this).refreshAsync(false, () -> {
            if (active == parameters) {
                active = null;
                jobFinished(parameters, false);
            }
        });
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters parameters) {
        if (active == parameters) {
            active = null;
        }
        return false;
    }
}
