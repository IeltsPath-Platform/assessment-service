package com.ieltspath.assessment.infrastructure.client;
import com.ieltspath.assessment.application.port.*;
import com.ieltspath.commonresilience.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
@Component
public class RestStaffDirectoryClient implements StaffDirectoryClient {
    private final RestClient client;
    private final ResilientCall resilient;
    private final AssessmentServiceTokenProvider tokens;
    public RestStaffDirectoryClient(RestClient.Builder builder,ResilientCall resilient,AssessmentServiceTokenProvider tokens,
            @Value("${assessment.user.base-url:http://localhost:8085}") String baseUrl) {
        this.client=builder.requestFactory(DownstreamRequestFactory.create(Duration.ofSeconds(3))).baseUrl(baseUrl).build();
        this.resilient=resilient;this.tokens=tokens;
    }
    @Override public List<StaffDirectoryProjection.Entry> lookup(List<UUID> ids) {
        if(ids.isEmpty()||ids.size()>50) throw new IllegalArgumentException("Lô tên nhân viên không hợp lệ.");
        Response response=resilient.call("user",CallKind.READ,()->client.post().uri("/internal/users/staff-directory/v1/lookup")
                .header("Authorization",tokens.authorizationHeader())
                .body(new Request(ids)).retrieve().body(Response.class));
        if(response==null||response.items()==null || response.items().size()!=ids.size()
                || response.items().stream().anyMatch(e->e.userId()==null||e.revision()<0||!ids.contains(e.userId()))
                || response.items().stream().map(StaffDirectoryProjection.Entry::userId).distinct().count()!=ids.size())
            throw new IllegalStateException("Dữ liệu tên nhân viên chưa đầy đủ.");
        return response.items();
    }
    private record Request(List<UUID> userIds) {}
    private record Response(List<StaffDirectoryProjection.Entry> items) {}
}
