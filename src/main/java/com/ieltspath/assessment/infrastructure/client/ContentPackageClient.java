package com.ieltspath.assessment.infrastructure.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ieltspath.assessment.application.exception.ContentUnavailableException;
import com.ieltspath.assessment.application.port.ContentPackageProvider;
import com.ieltspath.assessment.domain.vo.PlacementPool;
import com.ieltspath.commonresilience.CallKind;
import com.ieltspath.commonresilience.DownstreamRequestFactory;
import com.ieltspath.commonresilience.DownstreamUnavailableException;
import com.ieltspath.commonresilience.ResilientCall;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Reads {@code GET /internal/learning-content/package-versions/{id}} with the caller's bearer and correlation id. */
@Component
public class ContentPackageClient implements ContentPackageProvider {
    private final RestClient restClient;
    private final ResilientCall resilientCall;

    @Autowired
    public ContentPackageClient(RestClient.Builder builder,
                                @Value("${assessment.content.base-url:http://localhost:8082}") String contentBaseUrl,
                                ResilientCall resilientCall) {
        var requestFactory = DownstreamRequestFactory.create();
        this.restClient = builder.requestFactory(requestFactory).baseUrl(contentBaseUrl).build();
        this.resilientCall = resilientCall;
    }

    ContentPackageClient(RestClient.Builder builder, String contentBaseUrl) {
        this(builder, contentBaseUrl, ResilientCall.isolatedDefault());
    }

    @Override
    public Optional<PackageVersion> findPackageVersion(UUID packageVersionId) {
        VersionResponse response;
        try {
            response = resilientCall.call("content", CallKind.READ, () -> restClient.get()
                    .uri("/internal/learning-content/package-versions/{id}", packageVersionId)
                    .header(HttpHeaders.AUTHORIZATION, GatewayRequestContext.bearerToken())
                    .header("X-Correlation-Id", GatewayRequestContext.correlationId())
                    .retrieve()
                    .body(VersionResponse.class));
        } catch (HttpClientErrorException.NotFound exception) {
            return Optional.empty();
        } catch (DownstreamUnavailableException exception) {
            throw new ContentUnavailableException("Content Service could not provide the package version", exception);
        } catch (RestClientException exception) {
            throw new ContentUnavailableException("Content Service could not provide the package version", exception);
        }
        return Optional.of(toPackageVersion(packageVersionId, response));
    }

    private static PackageVersion toPackageVersion(UUID requested, VersionResponse response) {
        if (response == null || !requested.equals(response.packageVersionId()) || response.packageType() == null
                || response.sections() == null) {
            throw invalid();
        }
        PlacementPool pool = null;
        if (response.placementPool() != null) {
            try { pool = PlacementPool.valueOf(response.placementPool()); }
            catch (IllegalArgumentException ignored) { throw invalid(); }
        }
        return new PackageVersion(response.packageVersionId(), response.packageId(), response.packageType(),
                response.sections().stream().map(ContentPackageClient::toSection).toList(), pool,
                response.requiredFeatureKey(), response.title());
    }

    private static Section toSection(SectionResponse section) {
        if (section == null || section.sectionId() == null || section.items() == null) {
            throw invalid();
        }
        return new Section(section.sectionId(), section.title(), section.skill(), section.instructions(),
                section.sortOrder(), section.passage(), toAudio(section.audio()),
                section.items().stream().map(ContentPackageClient::toItem).toList(), section.partNo(),
                section.timeLimitSeconds(), section.groups() == null ? List.of() : section.groups().stream()
                        .map(group -> new QuestionGroup(group.groupId(), group.sortOrder(), group.formatCode(), group.instructions())).toList());
    }

    private static Audio toAudio(AudioResponse audio) {
        if (audio == null) return null;
        if (audio.assetId() == null || audio.mediaUrl() == null || audio.mediaUrl().isBlank()
                || (audio.durationSeconds() != null && audio.durationSeconds() < 0)) {
            throw invalid();
        }
        return new Audio(audio.assetId(), audio.mediaUrl(), audio.durationSeconds(), audio.transcript(),
                audio.stableUrl() == null || audio.stableUrl().isBlank() ? audio.mediaUrl() : audio.stableUrl());
    }

    private static Item toItem(ItemResponse item) {
        if (item == null || item.questionVersionId() == null || item.maxScore() == null
                || item.maxScore().signum() <= 0) {
            throw invalid();
        }
        List<Option> options = item.options() == null ? null : item.options().stream()
                .map(option -> new Option(option.optionKey(), option.content(), option.sortOrder()))
                .toList();
        List<KnowledgePointWeight> knowledgePoints = item.knowledgePointMappings() == null ? List.of()
                : item.knowledgePointMappings().stream().map(mapping -> {
                    if (mapping == null || mapping.knowledgePointId() == null || mapping.weight() == null
                            || mapping.weight().signum() < 0) {
                        throw invalid();
                    }
                    return new KnowledgePointWeight(mapping.knowledgePointId(), mapping.weight());
                }).toList();
        return new Item(item.questionVersionId(), item.sortOrder(), item.stem(), options, item.answerSpec(),
                item.explanation(), item.maxScore(), knowledgePoints, item.groupId(), item.images() == null ? List.of()
                : item.images().stream().filter(image -> image != null && image.mediaUrl() != null)
                        .map(image -> new ContentPackageProvider.Image(image.mediaUrl(), image.altText())).toList());
    }

    private static ContentUnavailableException invalid() {
        return new ContentUnavailableException("Content Service returned an invalid package version");
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record VersionResponse(UUID packageVersionId, UUID packageId, String packageType,
                                   List<SectionResponse> sections, String placementPool,
                                   String requiredFeatureKey, String title) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record SectionResponse(UUID sectionId, String title, String skill, String instructions, int sortOrder,
                                   String passage, AudioResponse audio, List<ItemResponse> items, Integer partNo,
                                   Integer timeLimitSeconds, List<GroupResponse> groups) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record GroupResponse(UUID groupId, int sortOrder, String formatCode, String instructions) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record AudioResponse(UUID assetId, String mediaUrl, Integer durationSeconds, String transcript,
                                 String stableUrl) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ItemResponse(UUID questionVersionId, int sortOrder, String stem, List<OptionResponse> options,
                                Map<String, Object> answerSpec, String explanation, BigDecimal maxScore,
                                List<MappingResponse> knowledgePointMappings, UUID groupId, List<ImageResponse> images) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ImageResponse(String mediaUrl, String altText) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record OptionResponse(String optionKey, String content, int sortOrder) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record MappingResponse(UUID knowledgePointId, BigDecimal weight) {}
}
