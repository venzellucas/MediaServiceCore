package com.liskovsoft.youtubeapi.search;

import com.liskovsoft.mediaserviceinterfaces.data.SearchOptions;
import org.junit.Test;

import java.util.Base64;

import static org.junit.Assert.*;

public class CombinedSearchFiltersTest {
    @Test public void keepsAllExistingSingleChoices() {
        for (int bit = 0; bit <= 18; bit++) {
            int option = 1 << bit;
            assertEquals("option " + option, SearchFilterHelper.toParams(option),
                    SearchFilterHelper.toParams(SearchOptions.COMBINE_FILTERS | option));
        }
        assertNull(SearchFilterHelper.toParams(SearchOptions.COMBINE_FILTERS));
        assertEquals("EgIQAg%3D%3D", SearchFilterHelper.toParams(SearchOptions.COMBINE_FILTERS | SearchOptions.TYPE_CHANNEL));
        assertEquals("EgIQAw%3D%3D", SearchFilterHelper.toParams(SearchOptions.COMBINE_FILTERS | SearchOptions.TYPE_PLAYLIST));
    }

    @Test public void retainsEveryFieldWhenCombiningCriteria() {
        int selected = SearchOptions.TYPE_PLAYLIST | SearchOptions.UPLOAD_DATE_THIS_WEEK |
                SearchOptions.DURATION_BETWEEN_4_20 | SearchOptions.FEATURE_LIVE |
                SearchOptions.FEATURE_HDR | SearchOptions.SORT_BY_UPLOAD_DATE;
        String params = SearchFilterHelper.toParams(SearchOptions.COMBINE_FILTERS | selected);
        byte[] data = Base64.getDecoder().decode(params.replace("%3D", "=").replace("%2B", "+").replace("%2F", "/"));
        assertArrayEquals(new byte[]{8, 2, 18, 11, 8, 3, 16, 3, 24, 3, 64, 1, (byte) 200, 1, 1}, data);
    }
}
