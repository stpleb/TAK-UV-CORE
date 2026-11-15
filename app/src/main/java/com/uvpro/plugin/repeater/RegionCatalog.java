package com.uvpro.plugin.repeater;

import java.util.Locale;

/**
 * RepeaterBook North America {@code state_id} values. US states use two-digit FIPS codes;
 * Canada and Mexico use RepeaterBook's own CA##/MX## identifiers (values as published by the
 * MIT-licensed RepeaterBook Python client). Anything else goes to the rest-of-world endpoint
 * by country name.
 */
public final class RegionCatalog {

    /** {label, state_id, abbreviation}. */
    public static final String[][] NA_STATES = {
            {"Alabama (AL)", "01", "AL"},
            {"Alaska (AK)", "02", "AK"},
            {"Arizona (AZ)", "04", "AZ"},
            {"Arkansas (AR)", "05", "AR"},
            {"California (CA)", "06", "CA"},
            {"Colorado (CO)", "08", "CO"},
            {"Connecticut (CT)", "09", "CT"},
            {"Delaware (DE)", "10", "DE"},
            {"District of Columbia (DC)", "11", "DC"},
            {"Florida (FL)", "12", "FL"},
            {"Georgia (GA)", "13", "GA"},
            {"Hawaii (HI)", "15", "HI"},
            {"Idaho (ID)", "16", "ID"},
            {"Illinois (IL)", "17", "IL"},
            {"Indiana (IN)", "18", "IN"},
            {"Iowa (IA)", "19", "IA"},
            {"Kansas (KS)", "20", "KS"},
            {"Kentucky (KY)", "21", "KY"},
            {"Louisiana (LA)", "22", "LA"},
            {"Maine (ME)", "23", "ME"},
            {"Maryland (MD)", "24", "MD"},
            {"Massachusetts (MA)", "25", "MA"},
            {"Michigan (MI)", "26", "MI"},
            {"Minnesota (MN)", "27", "MN"},
            {"Mississippi (MS)", "28", "MS"},
            {"Missouri (MO)", "29", "MO"},
            {"Montana (MT)", "30", "MT"},
            {"Nebraska (NE)", "31", "NE"},
            {"Nevada (NV)", "32", "NV"},
            {"New Hampshire (NH)", "33", "NH"},
            {"New Jersey (NJ)", "34", "NJ"},
            {"New Mexico (NM)", "35", "NM"},
            {"New York (NY)", "36", "NY"},
            {"North Carolina (NC)", "37", "NC"},
            {"North Dakota (ND)", "38", "ND"},
            {"Ohio (OH)", "39", "OH"},
            {"Oklahoma (OK)", "40", "OK"},
            {"Oregon (OR)", "41", "OR"},
            {"Pennsylvania (PA)", "42", "PA"},
            {"Rhode Island (RI)", "44", "RI"},
            {"South Carolina (SC)", "45", "SC"},
            {"South Dakota (SD)", "46", "SD"},
            {"Tennessee (TN)", "47", "TN"},
            {"Texas (TX)", "48", "TX"},
            {"Utah (UT)", "49", "UT"},
            {"Vermont (VT)", "50", "VT"},
            {"Virginia (VA)", "51", "VA"},
            {"Washington (WA)", "53", "WA"},
            {"West Virginia (WV)", "54", "WV"},
            {"Wisconsin (WI)", "55", "WI"},
            {"Wyoming (WY)", "56", "WY"},
            {"American Samoa (AS)", "60", "AS"},
            {"Guam (GU)", "66", "GU"},
            {"Northern Mariana Islands (MP)", "69", "MP"},
            {"Puerto Rico (PR)", "72", "PR"},
            {"Virgin Islands (VI)", "78", "VI"},
            {"Alberta, Canada", "CA01", "AB"},
            {"British Columbia, Canada", "CA02", "BC"},
            {"Manitoba, Canada", "CA03", "MB"},
            {"New Brunswick, Canada", "CA04", "NB"},
            {"Nova Scotia, Canada", "CA07", "NS"},
            {"Ontario, Canada", "CA08", "ON"},
            {"Prince Edward Island, Canada", "CA09", "PE"},
            {"Quebec, Canada", "CA10", "QC"},
            {"Saskatchewan, Canada", "CA11", "SK"},
            {"Yukon, Canada", "CA12", "YT"},
            {"Northwest Territories, Canada", "CA13", "NT"},
            {"Nunavut, Canada", "CA14", "NU"},
            {"Aguascalientes, Mexico", "MX01", "AGU"},
            {"Baja California, Mexico", "MX02", "BCN"},
            {"Baja California Sur, Mexico", "MX03", "BCS"},
            {"Campeche, Mexico", "MX04", "CAM"},
            {"Chiapas, Mexico", "MX05", "CHP"},
            {"Chihuahua, Mexico", "MX06", "CHH"},
            {"Coahuila, Mexico", "MX07", "COA"},
            {"Colima, Mexico", "MX08", "COL"},
            {"Mexico City, Mexico", "MX09", "CMX"},
            {"Durango, Mexico", "MX10", "DUR"},
            {"Guanajuato, Mexico", "MX11", "GUA"},
            {"Guerrero, Mexico", "MX12", "GRO"},
            {"Hidalgo, Mexico", "MX13", "HID"},
            {"Jalisco, Mexico", "MX14", "JAL"},
            {"Mexico (state), Mexico", "MX15", "MEX"},
            {"Michoacan, Mexico", "MX16", "MIC"},
            {"Morelos, Mexico", "MX17", "MOR"},
            {"Nayarit, Mexico", "MX18", "NAY"},
            {"Nuevo Leon, Mexico", "MX19", "NLE"},
            {"Oaxaca, Mexico", "MX20", "OAX"},
            {"Puebla, Mexico", "MX21", "PUE"},
            {"Queretaro, Mexico", "MX22", "QUE"},
            {"Quintana Roo, Mexico", "MX23", "ROO"},
            {"San Luis Potosi, Mexico", "MX24", "SLP"},
            {"Sinaloa, Mexico", "MX25", "SIN"},
            {"Sonora, Mexico", "MX26", "SON"},
            {"Tabasco, Mexico", "MX27", "TAB"},
            {"Tamaulipas, Mexico", "MX28", "TAM"},
            {"Tlaxcala, Mexico", "MX29", "TLA"},
            {"Veracruz, Mexico", "MX30", "VER"},
            {"Yucatan, Mexico", "MX31", "YUC"},
            {"Zacatecas, Mexico", "MX32", "ZAC"},
    };

    private RegionCatalog() {
    }

    /** Index of a state by name, abbreviation or id; -1 when not found. */
    public static int find(String query) {
        if (query == null) return -1;
        String q = query.trim().toLowerCase(Locale.US);
        if (q.isEmpty()) return -1;
        for (int i = 0; i < NA_STATES.length; i++) {
            String[] s = NA_STATES[i];
            if (s[1].equalsIgnoreCase(q) || s[2].equalsIgnoreCase(q)
                    || s[0].toLowerCase(Locale.US).startsWith(q)) {
                return i;
            }
        }
        return -1;
    }
}
