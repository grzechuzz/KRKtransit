package pl.krktransit.journeyplanner.adapter.inbound.grpc;

import java.time.Duration;
import java.util.Objects;
import pl.krktransit.journeyplanner.contracts.v1.Journey;
import pl.krktransit.journeyplanner.contracts.v1.Transfer;
import pl.krktransit.journeyplanner.contracts.v1.TransferState;
import pl.krktransit.journeyplanner.domain.routing.Ride;
import pl.krktransit.journeyplanner.domain.routing.TransferPolicy;

final class JourneyMapper {
    private final TransferPolicy transfers;
    private final RideMapper rides = new RideMapper();

    JourneyMapper(TransferPolicy transfers) {
        this.transfers = Objects.requireNonNull(transfers, "transfers");
    }

    Journey map(pl.krktransit.journeyplanner.domain.routing.Journey journey) {
        var response = Journey.newBuilder();
        journey.rides().forEach(ride -> response.addRides(rides.map(ride)));
        for (int next = 1; next < journey.rides().size(); next++) {
            response.addTransfers(transfer(journey.rides().get(next - 1), journey.rides().get(next)));
        }
        return response.build();
    }

    private Transfer transfer(Ride arriving, Ride departing) {
        Duration slack = transfers.slack(arriving.arrival(), departing.departure());
        return Transfer.newBuilder().setWalkSeconds(0).setSlackSeconds(Math.toIntExact(slack.toSeconds()))
                .setState(state(slack)).setScheduleBased(true).build();
    }

    private TransferState state(Duration slack) {
        return transfers.isShort(slack) ? TransferState.TRANSFER_STATE_SHORT : TransferState.TRANSFER_STATE_OK;
    }
}
