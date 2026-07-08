package io.dataease.fork.sync;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class DatasetSyncScheduleInitializer implements ApplicationRunner {

    private final DatasetSyncScheduleRegistrar scheduleRegistrar;

    public DatasetSyncScheduleInitializer(DatasetSyncScheduleRegistrar scheduleRegistrar) {
        this.scheduleRegistrar = scheduleRegistrar;
    }

    @Override
    public void run(ApplicationArguments args) {
        scheduleRegistrar.initAll();
    }
}
