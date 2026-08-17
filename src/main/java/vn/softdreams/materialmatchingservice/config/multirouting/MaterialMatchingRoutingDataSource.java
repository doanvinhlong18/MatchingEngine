package vn.softdreams.materialmatchingservice.config.multirouting;

import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;

public class MaterialMatchingRoutingDataSource extends AbstractRoutingDataSource {

    @Override
    protected Object determineCurrentLookupKey() {
        return MaterialMatchingDataSourceContextHolder.get(); // "133_1" | "133_2" | "200_1" | "200_2"
    }
}
