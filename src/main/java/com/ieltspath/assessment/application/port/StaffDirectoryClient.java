package com.ieltspath.assessment.application.port;
import java.util.List;
import java.util.UUID;
public interface StaffDirectoryClient {
    List<StaffDirectoryProjection.Entry> lookup(List<UUID> ids);
}
