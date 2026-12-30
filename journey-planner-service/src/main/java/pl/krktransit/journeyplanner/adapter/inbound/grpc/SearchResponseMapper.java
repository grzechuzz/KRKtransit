package pl.krktransit.journeyplanner.adapter.inbound.grpc;

import pl.krktransit.journeyplanner.application.search.Notice;
import pl.krktransit.journeyplanner.application.search.SearchResult;
import pl.krktransit.journeyplanner.contracts.v1.JourneyCard;
import pl.krktransit.journeyplanner.contracts.v1.NoticeType;
import pl.krktransit.journeyplanner.contracts.v1.SearchJourneysResponse;
import pl.krktransit.journeyplanner.contracts.v1.SearchStatus;
import pl.krktransit.journeyplanner.domain.routing.TransferPolicy;

final class SearchResponseMapper {
    private final JourneyMapper journeys;

    SearchResponseMapper(TransferPolicy transfers) {
        journeys = new JourneyMapper(transfers);
    }

    SearchJourneysResponse map(SearchResult result) {
        var response = SearchJourneysResponse.newBuilder().setStatus(status(result.status()))
                .setIncompleteRange(result.incompleteRange());
        result.cards().forEach(card -> response.addCards(card(card)));
        result.notices().forEach(notice -> response.addNotices(notice(notice)));
        result.snapshotTime().ifPresent(time -> response.setSnapshotTime(ProtoValues.timestamp(time)));
        result.searched().ifPresent(range -> response.setSearchedFrom(ProtoValues.timestamp(range.from()))
                .setSearchedTo(ProtoValues.timestamp(range.to())));
        return response.build();
    }

    private JourneyCard card(pl.krktransit.journeyplanner.domain.ranking.JourneyCard card) {
        var response = JourneyCard.newBuilder().setJourney(journeys.map(card.journey()));
        card.otherDepartures().forEach(other -> response.addOtherDepartures(journeys.map(other)));
        return response.build();
    }

    private static pl.krktransit.journeyplanner.contracts.v1.Notice notice(Notice notice) {
        return pl.krktransit.journeyplanner.contracts.v1.Notice.newBuilder().setType(type(notice.type()))
                .setFeedId(ProtoValues.feed(notice.feed())).setServiceDate(notice.serviceDate().toString()).build();
    }

    private static NoticeType type(Notice.Type type) {
        return switch (type) {
            case CARRIER_WITHOUT_TRIPS -> NoticeType.NOTICE_TYPE_CARRIER_WITHOUT_TRIPS;
            case CARRIER_NOT_COVERED -> NoticeType.NOTICE_TYPE_CARRIER_NOT_COVERED;
            case CARRIER_TIMETABLE_UNAVAILABLE -> NoticeType.NOTICE_TYPE_CARRIER_TIMETABLE_UNAVAILABLE;
        };
    }

    private static SearchStatus status(pl.krktransit.journeyplanner.application.search.SearchStatus status) {
        return switch (status) {
            case OK -> SearchStatus.SEARCH_STATUS_OK;
            case NO_CONNECTION_IN_RANGE -> SearchStatus.SEARCH_STATUS_NO_CONNECTION_IN_RANGE;
            case TIMETABLE_UNAVAILABLE -> SearchStatus.SEARCH_STATUS_TIMETABLE_UNAVAILABLE;
            case DATE_OUT_OF_RANGE -> SearchStatus.SEARCH_STATUS_DATE_OUT_OF_RANGE;
            case NO_WALKING_ACCESS -> SearchStatus.SEARCH_STATUS_NO_WALKING_ACCESS;
            case SEARCH_LIMIT_REACHED -> SearchStatus.SEARCH_STATUS_SEARCH_LIMIT_REACHED;
            case STOP_NOT_SERVED -> SearchStatus.SEARCH_STATUS_STOP_NOT_SERVED;
        };
    }
}
