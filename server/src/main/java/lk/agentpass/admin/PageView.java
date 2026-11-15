package lk.agentpass.admin;

import java.util.List;

/**
 * One page of a list.
 *
 * @param page  the page number, from 0
 * @param total how many items there are on all pages
 */
public record PageView<T>(List<T> items, int page, int size, long total) {

    public PageView {
        items = List.copyOf(items);
    }
}
