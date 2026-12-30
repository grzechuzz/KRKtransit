package pl.krktransit.journeyplanner.routing;

import java.util.Arrays;

final class Connections {
    final int[] from;
    final int[] to;
    final int[] vehicle;
    final int[] departure;
    final int[] arrival;
    final boolean[] boards;
    final boolean[] alights;

    Connections(int size) {
        from = new int[size];
        to = new int[size];
        vehicle = new int[size];
        departure = new int[size];
        arrival = new int[size];
        boards = new boolean[size];
        alights = new boolean[size];
    }

    int size() {
        return departure.length;
    }

    int firstDepartingFrom(long time) {
        int low = 0;
        int high = size();
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (departure[middle] < time) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }

    Connections orderedByDeparture() {
        long[] order = new long[size()];
        for (int index = 0; index < order.length; index++) {
            order[index] = ((long) departure[index] << Integer.SIZE) | index;
        }
        Arrays.sort(order);
        Connections ordered = new Connections(size());
        for (int position = 0; position < order.length; position++) {
            ordered.copy(position, this, (int) order[position]);
        }
        return ordered;
    }

    Connections runningBackInTime() {
        Connections reversed = new Connections(size());
        for (int index = 0; index < size(); index++) {
            reversed.copyBackwards(size() - 1 - index, this, index);
        }
        return reversed;
    }

    private void copy(int target, Connections other, int index) {
        from[target] = other.from[index];
        to[target] = other.to[index];
        vehicle[target] = other.vehicle[index];
        departure[target] = other.departure[index];
        arrival[target] = other.arrival[index];
        boards[target] = other.boards[index];
        alights[target] = other.alights[index];
    }

    private void copyBackwards(int target, Connections other, int index) {
        from[target] = other.to[index];
        to[target] = other.from[index];
        vehicle[target] = other.vehicle[index];
        departure[target] = -other.arrival[index];
        arrival[target] = -other.departure[index];
        boards[target] = other.alights[index];
        alights[target] = other.boards[index];
    }
}
