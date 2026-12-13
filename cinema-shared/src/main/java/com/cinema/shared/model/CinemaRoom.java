package com.cinema.shared.model;

import java.io.Serial;
import java.io.Serializable;
import java.util.Objects;

/**
 * Thông tin phòng chiếu phim.
 */
public class CinemaRoom implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private String id;
    private String name;
    private int totalRows;
    private int totalCols;

    public CinemaRoom() {
    }

    public CinemaRoom(String id, String name, int totalRows, int totalCols) {
        this.id = id;
        this.name = name;
        this.totalRows = totalRows;
        this.totalCols = totalCols;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public int getTotalRows() {
        return totalRows;
    }

    public void setTotalRows(int totalRows) {
        this.totalRows = totalRows;
    }

    public int getTotalCols() {
        return totalCols;
    }

    public void setTotalCols(int totalCols) {
        this.totalCols = totalCols;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof CinemaRoom that)) return false;
        return Objects.equals(id, that.id);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id);
    }

    @Override
    public String toString() {
        return name + " (" + totalRows + "x" + totalCols + ")";
    }
}
