// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import java.util.List;
import java.util.Locale;

/** City IDs offered by the non-Huami world-clock picker, in its resource order. */
public final class BandWorldClockCities {
    public record City(String code, String label, String nameEn, String zone) {
        public String displayLabel() {
            return label + " · " + code;
        }

        private boolean matches(String query) {
            return contains(label, query) || contains(code, query)
                    || contains(nameEn, query) || contains(zone, query);
        }
    }

    // Mi Fitness 3.59.2 APK SHA-256: 112e603b8342cb134402a6dcabdf3ec16fd5171ec65a1d5f7cb7efd83cb0995d
    // ChooseWorldClockViewModel selects cities_id_ble. CityTimeZoneHelper joins cities_id_miui,
    // cities_tz_miui and device_settings_cities_names_miui by index (including the C316 Taipei override).
    private static final List<City> BLE = List.of(
            new City("C205", "檀香山", "Honolulu", "Pacific/Honolulu"),
            new City("C296", "阿拉斯加", "Alaska", "America/Anchorage"),
            new City("C94", "温哥华", "Vancouver", "America/Vancouver"),
            new City("C73", "蒙特雷", "Monterey", "America/Monterrey"),
            new City("C67", "洛杉矶", "Los Angeles", "America/Los_Angeles"),
            new City("C47", "埃德蒙顿", "Edmonton", "America/Edmonton"),
            new City("C297", "凤凰城", "Phoenix", "America/Phoenix"),
            new City("C72", "墨西哥城", "Mexico City", "America/Mexico_City"),
            new City("C95", "温尼伯", "Winnipeg", "America/Winnipeg"),
            new City("C40", "芝加哥", "Chicago", "America/Chicago"),
            new City("C52", "危地马拉", "Guatemala", "America/Guatemala"),
            new City("C227", "圣萨尔瓦多", "San Salvador", "America/Guatemala"),
            new City("C292", "特古西加尔巴", "Tegucigalpa", "America/Tegucigalpa"),
            new City("C69", "马那瓜", "Managua", "America/Managua"),
            new City("C55", "哈瓦那", "Havana", "America/Havana"),
            new City("C242", "亚特兰大", "Atlanta", "America/New_York"),
            new City("C93", "多伦多", "Toronto", "America/Toronto"),
            new City("C76", "拿骚", "Nassau", "America/Nassau"),
            new City("C66", "利马", "Lima", "America/Lima"),
            new City("C299", "金斯顿", "Kingston", "America/Jamaica"),
            new City("C77", "纽约", "New York", "America/New_York"),
            new City("C65", "拉巴斯", "Nuestra Señora de La Paz", "America/La_Paz"),
            new City("C291", "圣胡安", "San Juan", "America/Puerto_Rico"),
            new City("C38", "加拉加斯", "Caracas", "America/Caracas"),
            new City("C278", "圣地亚哥", "Santiago", "America/Santiago"),
            new City("C32", "亚松森", "Asunción", "America/Asuncion"),
            new City("C36", "布宜诺斯艾利斯", "Buenos Aires", "America/Buenos_Aires"),
            new City("C74", "蒙得维的亚", "Montevideo", "America/Montevideo"),
            new City("C265", "巴西利亚", "Brasília", "America/Sao_Paulo"),
            new City("C300", "普拉亚", "Praia", "Atlantic/Cape_Verde"),
            new City("C301", "雷克雅未克", "Reykjavik", "Atlantic/Reykjavik"),
            new City("C173", "里斯本", "Lisbon", "Europe/Lisbon"),
            new City("C8", "卡萨布兰卡", "Casablanca", "Africa/Casablanca"),
            new City("C168", "都柏林", "Dublin", "Europe/Dublin"),
            new City("C174", "伦敦", "London", "Europe/London"),
            new City("C176", "马德里", "Madrid", "Europe/Madrid"),
            new City("C182", "巴黎", "Paris", "Europe/Paris"),
            new City("C21", "拉各斯", "Lagos", "Africa/Lagos"),
            new City("C4", "阿尔及尔", "Algiers", "Africa/Algiers"),
            new City("C163", "布鲁塞尔", "Brussels", "Europe/Brussels"),
            new City("C156", "阿姆斯特丹", "Amsterdam", "Europe/Amsterdam"),
            new City("C302", "日内瓦", "Geneva", "Europe/Zurich"),
            new City("C261", "法兰克福", "Frankfurt", "Europe/Berlin"),
            new City("C181", "奥斯陆", "Oslo", "Europe/Oslo"),
            new City("C167", "哥本哈根", "Copenhagen", "Europe/Copenhagen"),
            new City("C185", "罗马", "Rome", "Europe/Rome"),
            new City("C161", "柏林", "Berlin", "Europe/Berlin"),
            new City("C183", "布拉格", "Prague", "Europe/Prague"),
            new City("C198", "萨格勒布", "Zagreb", "Europe/Zagreb"),
            new City("C194", "维也纳", "Vienna", "Europe/Vienna"),
            new City("C191", "斯德哥尔摩", "Stockholm", "Europe/Stockholm"),
            new City("C165", "布达佩斯", "Budapest", "Europe/Budapest"),
            new City("C197", "华沙", "Warsaw", "Europe/Warsaw"),
            new City("C303", "温得和克", "Windhoek", "Africa/Windhoek"),
            new City("C266", "开普敦", "Cape Town", "Africa/Johannesburg"),
            new City("C304", "索非亚", "Sofia", "Europe/Sofia"),
            new City("C305", "雅典", "Athens", "Europe/Athens"),
            new City("C192", "塔林", "Tallinn", "Europe/Tallinn"),
            new City("C170", "赫尔辛基", "Helsinki", "Europe/Helsinki"),
            new City("C164", "布加勒斯特", "Bucharest", "Europe/Bucharest"),
            new City("C284", "基辅", "Kyiv", "Europe/Bucharest"),
            new City("C15", "哈拉雷", "Harare", "Africa/Harare"),
            new City("C7", "开罗", "Cairo", "Africa/Cairo"),
            new City("C116", "耶路撒冷", "Jerusalem", "Asia/Jerusalem"),
            new City("C106", "贝鲁特", "Beirut", "Asia/Beirut"),
            new City("C306", "加里宁格勒", "Kaliningrad", "Europe/Kaliningrad"),
            new City("C99", "安曼", "Amman", "Asia/Amman"),
            new City("C307", "喀土穆", "Khartoum", "Africa/Khartoum"),
            new City("C178", "明斯克", "Minsk", "Europe/Minsk"),
            new City("C172", "伊斯坦布尔", "Istanbul", "Europe/Istanbul"),
            new City("C263", "安卡拉", "Ankara", "Europe/Istanbul"),
            new City("C285", "圣彼得堡", "St. Petersburg", "Europe/Moscow"),
            new City("C308", "内罗毕", "Nairobi", "Africa/Nairobi"),
            new City("C180", "莫斯科", "Moscow", "Europe/Moscow"),
            new City("C3", "亚的斯亚贝巴", "Addis Ababa", "Africa/Addis_Ababa"),
            new City("C102", "巴格达", "Baghdad", "Asia/Baghdad"),
            new City("C309", "亚丁", "Aden", "Asia/Aden"),
            new City("C129", "利雅得", "Riyadh", "Asia/Riyadh"),
            new City("C310", "安塔那那利佛", "Antananarivo", "Indian/Antananarivo"),
            new City("C311", "科威特", "Kuwait", "Asia/Kuwait"),
            new City("C134", "德黑兰", "Tehran", "Asia/Tehran"),
            new City("C312", "阿布扎比", "Abu Dhabi", "Asia/Dubai"),
            new City("C124", "马斯喀特", "Muscat", "Asia/Muscat"),
            new City("C313", "萨马拉", "Samara", "Europe/Samara"),
            new City("C117", "喀布尔", "Kabul", "Asia/Kabul"),
            new City("C118", "卡拉奇", "Karachi", "Asia/Karachi"),
            new City("C267", "伊斯兰堡", "Islamabad", "Asia/Karachi"),
            new City("C314", "新德里", "New Delhi", "Asia/Kolkata"),
            new City("C253", "孟买", "Mumbai", "Asia/Kolkata"),
            new City("C119", "加德满都", "Kathmandu", "Asia/Kathmandu"),
            new City("C109", "达卡", "Dhaka", "Asia/Dhaka"),
            new City("C98", "阿拉木图", "Almaty", "Asia/Almaty"),
            new City("C128", "仰光", "Yangon", "Asia/Rangoon"),
            new City("C315", "新西伯利亚", "Novosibirsk", "Asia/Novosibirsk"),
            new City("C125", "金边", "Phnom Penh", "Asia/Phnom_Penh"),
            new City("C105", "曼谷", "Bangkok", "Asia/Bangkok"),
            new City("C262", "河内", "Hanoi", "Asia/Bangkok"),
            new City("C115", "雅加达", "Jakarta", "Asia/Jakarta"),
            new City("C120", "吉隆坡", "Kuala Lumpur", "Asia/Kuala_Lumpur"),
            new City("C132", "新加坡", "Singapore", "Asia/Singapore"),
            new City("C114", "香港", "Hong Kong", "Asia/Hong_Kong"),
            new City("C252", "北京", "Beijing", "Asia/Shanghai"),
            new City("C316", "台北", "Taipei", "Asia/Taipei"),
            new City("C149", "珀斯", "Perth", "Australia/Perth"),
            new City("C317", "伊尔库茨克", "Irkutsk", "Asia/Irkutsk"),
            new City("C123", "马尼拉", "Manila", "Asia/Manila"),
            new City("C130", "首尔", "Seoul", "Asia/Seoul"),
            new City("C126", "平壤", "Pyongyang", "Asia/Pyongyang"),
            new City("C136", "东京", "Tokyo", "Asia/Tokyo"),
            new City("C318", "赤塔", "Chita", "Asia/Chita"),
            new City("C146", "达尔文", "Darwin", "Australia/Darwin"),
            new City("C319", "符拉迪沃斯托克", "Vladivostok", "Asia/Vladivostok"),
            new City("C144", "布里斯班", "Brisbane", "Australia/Brisbane"),
            new City("C151", "悉尼", "Sydney", "Australia/Sydney"),
            new City("C143", "阿德莱德", "Adelaide", "Australia/Adelaide"),
            new City("C321", "马加丹", "Magadan", "Asia/Magadan"),
            new City("C322", "堪察加", "Kamchatka", "Asia/Kamchatka"),
            new City("C323", "苏瓦", "Suva", "Pacific/Fiji"),
            new City("C202", "奥克兰", "Auckland", "Pacific/Auckland"),
            new City("C206", "圣诞岛", "Kiritimati", "Australia/Kiritimati"),
            new City("C230", "华盛顿", "Washington D.C.", "America/New_York"),
            new City("C224", "旧金山", "San Francisco", "America/Los_Angeles"),
            new City("C325", "惠灵顿", "Wellington", "Pacific/Auckland"),
            new City("C268", "里约热内卢", "Rio de Janeiro", "America/Sao_Paulo"),
            new City("C110", "迪拜", "Dubai", "Asia/Dubai"));

    private BandWorldClockCities() {}

    static City find(String code) {
        return BLE.stream().filter(city -> city.code().equals(code)).findFirst().orElse(null);
    }

    /** Search without changing picker order or considering cities already on the band. */
    public static List<City> search(String query, List<String> savedCodes) {
        if (!BandWorldClockCommand.canAdd(savedCodes)) return List.of();
        String term = query.strip().toLowerCase(Locale.ROOT);
        return BLE.stream().filter(city -> !savedCodes.contains(city.code()) && city.matches(term)).toList();
    }

    private static boolean contains(String value, String query) {
        return value.toLowerCase(Locale.ROOT).contains(query);
    }
}
