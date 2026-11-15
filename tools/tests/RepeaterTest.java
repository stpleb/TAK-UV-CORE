import com.uvpro.plugin.repeater.*;
import java.util.*;

public class RepeaterTest {
    static int f=0,p=0; static void check(boolean c,String m){ if(c)p++; else {f++; System.out.println("FAIL: "+m);} }
    public static void main(String[] a){
        String json = "{\"count\":3,\"results\":[" +
          "{\"State ID\":\"48\",\"Rptr ID\":101,\"Frequency\":\"145.11000\",\"Input Freq\":\"144.51000\",\"PL\":\"110.9\",\"TSQ\":\"\",\"Nearest City\":\"Weatherford\",\"State\":\"Texas\",\"Country\":\"United States\",\"Lat\":\"32.7593\",\"Long\":\"-97.7972\",\"Callsign\":\"W5PC\",\"Use\":\"OPEN\",\"Operational Status\":\"On-air\",\"FM Analog\":\"Yes\",\"DMR\":\"No\",\"Notes\":\"Parker \\\"County\\\" ARC\"}," +
          "{\"State ID\":\"48\",\"Rptr ID\":102,\"Frequency\":\"442.12500\",\"Input Freq\":\"447.12500\",\"PL\":\"D023\",\"TSQ\":\"D023\",\"Nearest City\":\"Fort Worth\",\"State\":\"Texas\",\"Lat\":\"32.75\",\"Long\":\"-97.33\",\"Callsign\":\"K5FTW\",\"Use\":\"CLOSED\",\"Operational Status\":\"On-air\",\"FM Analog\":\"No\",\"DMR\":\"Yes\"}," +
          "{\"State ID\":\"48\",\"Rptr ID\":103,\"Frequency\":\"147.28000\",\"Input Freq\":\"147.88000\",\"PL\":\"CSQ\",\"Nearest City\":\"Abilene\",\"State\":\"Texas\",\"Lat\":\"32.45\",\"Long\":\"-99.73\",\"Callsign\":\"N5AB\",\"Use\":\"OPEN\",\"Operational Status\":\"Off-air\",\"FM Analog\":\"Yes\"}]}";
        RepeaterParsers.Result r = RepeaterParsers.parseRepeaterBookJson(json);
        check(r.ok() && r.records.size()==3 && r.reportedCount==3, "json parse 3");
        RepeaterRecord w = r.records.get(0);
        check(w.callsign.equals("W5PC") && Math.abs(w.outputMHz-145.11)<1e-6 && Math.abs(w.offsetMHz()+0.6)<1e-6, "W5PC freqs");
        check(w.uplinkTone.equals("110.9") && w.downlinkTone.isEmpty(), "tones W5PC");
        check(w.notes.equals("Parker \"County\" ARC"), "escaped quotes");
        check(r.records.get(1).uplinkTone.equals("D023") && !r.records.get(1).analogFm && r.records.get(1).modesSummary.equals("DMR"), "DCS + DMR-only");
        check(r.records.get(2).uplinkTone.isEmpty() && !r.records.get(2).isOnAir(), "CSQ none, off-air");
        check(w.summaryLine().equals("145.1100 -0.600 T110.9  W5PC"), "summary " + w.summaryLine());
        check(w.channelName().equals("W5PC"), "channel name");

        RepeaterQuery q = new RepeaterQuery();
        q.centerLat = 32.7579; q.centerLon = -97.6517; // Aledo-ish
        List<RepeaterQuery.Hit> hits = q.apply(r.records);
        check(hits.size()==1 && hits.get(0).record.callsign.equals("W5PC"), "default filter: analog on-air only -> W5PC (got "+hits.size()+")");
        check(hits.get(0).distanceKm > 10 && hits.get(0).distanceKm < 16, "distance ~13.6km: "+hits.get(0).distanceKm);
        q.analogOnly=false; q.onAirOnly=false; hits=q.apply(r.records);
        check(hits.size()==3 && hits.get(0).record.callsign.equals("W5PC") && hits.get(2).record.callsign.equals("N5AB"), "sorted by distance");
        q.radiusKm=50; check(q.apply(r.records).size()==2, "radius 50km");
        q.radiusKm=0; q.text="k5f"; check(q.apply(r.records).size()==1, "text callsign");
        q.text="147.2"; check(q.apply(r.records).size()==1, "text freq prefix");
        q.text=""; q.band=RepeaterQuery.Band.VHF_2M; check(q.apply(r.records).size()==2, "2m band");
        q.band=RepeaterQuery.Band.UHF_70CM; check(q.apply(r.records).size()==1, "70cm band");
        q.band=RepeaterQuery.Band.UVPRO; q.openOnly=true; check(q.apply(r.records).size()==2, "open only");

        // errors
        RepeaterParsers.Result e = RepeaterParsers.parseRepeaterBookJson("{\"status\":\"error\",\"code\":\"auth_missing\",\"message\":\"Token required\"}");
        check(!e.ok() && e.error.contains("auth_missing") && e.error.contains("Token required"), "error parse: "+e.error);
        check(RepeaterParsers.parseRepeaterBookJson("{\"count\":0}").ok(), "empty count ok");
        check(!RepeaterParsers.parseRepeaterBookJson("<html>").ok(), "html rejected");

        // RepeaterBook CSV
        String rbcsv = "Callsign,Frequency (MHz),Input Frequency (MHz),Offset (MHz),Tone,City,County,State,Country,Landmark,Latitude,Longitude,FM (analog),DMR,PL Tone,TSQ Tone\r\n"
          + "W5PC,145.11000,144.51000,-0.6,110.9,\"Weatherford, Parker\",Parker,Texas,United States,,32.7593,-97.7972,Yes,,110.9,CSQ\r\n"
          + "K5DMR,442.500,447.500,5,,Dallas,,Texas,United States,,32.78,-96.80,,Yes,,\r\n";
        RepeaterParsers.Result c = RepeaterParsers.parseCsv(rbcsv);
        check(c.ok() && c.records.size()==2, "rb csv rows");
        check(c.records.get(0).city.equals("Weatherford, Parker") && c.records.get(0).hasLocation() && c.records.get(0).uplinkTone.equals("110.9") && c.records.get(0).downlinkTone.isEmpty(), "rb csv fields");
        check(!c.records.get(1).analogFm, "dmr only csv");

        // CHIRP CSV
        String chirp = "Location,Name,Frequency,Duplex,Offset,Tone,rToneFreq,cToneFreq,DtcsCode,DtcsPolarity,Mode,TStep,Skip,Comment\n"
          + "0,W5PC,145.110000,-,0.600000,Tone,110.9,88.5,023,NN,FM,5.00,,Weatherford\n"
          + "1,K5X,442.125000,+,5.000000,DTCS,88.5,88.5,023,NN,FM,5.00,,\n"
          + "2,SIMPLEX,146.520000,,0.000000,,88.5,88.5,023,NN,FM,5.00,,\n"
          + "3,SPLIT,145.000000,split,147.000000,TSQL,88.5,100.0,023,NN,FM,5.00,,\n";
        RepeaterParsers.Result ch = RepeaterParsers.parseCsv(chirp);
        check(ch.ok() && ch.records.size()==4, "chirp rows");
        check(Math.abs(ch.records.get(0).inputMHz-144.51)<1e-6 && ch.records.get(0).uplinkTone.equals("110.9") && ch.records.get(0).downlinkTone.isEmpty(), "chirp tone");
        check(Math.abs(ch.records.get(1).inputMHz-447.125)<1e-6 && ch.records.get(1).uplinkTone.equals("D023") && ch.records.get(1).downlinkTone.equals("D023"), "chirp dtcs");
        check(Math.abs(ch.records.get(2).inputMHz-146.52)<1e-6 && ch.records.get(2).uplinkTone.isEmpty(), "simplex");
        check(Math.abs(ch.records.get(3).inputMHz-147.0)<1e-6 && ch.records.get(3).uplinkTone.equals("100.0") && ch.records.get(3).downlinkTone.equals("100.0"), "split tsql");
        check(!RepeaterParsers.parseCsv("a,b\n1,2\n").ok(), "unknown csv");

        check(RegionCatalog.NA_STATES[RegionCatalog.find("TX")][1].equals("48"), "TX=48");
        check(RegionCatalog.NA_STATES[RegionCatalog.find("Ontario")][1].equals("CA08"), "Ontario CA08");
        // HearHam open list: Hz frequencies, signed Hz offset, CC colour codes, operational flag.
        String hh = "[" +
          "{\"id\":1,\"callsign\":\"VE7RHS\",\"latitude\":49.26973,\"longitude\":-123.24992,\"city\":\"Vancouver, BC Canada\",\"group\":\"IRLP\",\"internet_node\":\"1000\",\"mode\":\"FM\",\"encode\":\"100.0\",\"decode\":\"100\",\"frequency\":145270000,\"offset\":-600000,\"description\":\"IRLP node\",\"power\":\"unknown\",\"operational\":1,\"restriction\":\"\"}," +
          "{\"id\":2,\"callsign\":\"W1DMR\",\"latitude\":42.3,\"longitude\":-71.1,\"city\":\"Boston\",\"group\":\"\",\"internet_node\":\"\",\"mode\":\"DMR    \",\"encode\":\"CC1\",\"decode\":\"CC1\",\"frequency\":442100000,\"offset\":5000000,\"description\":\"\",\"power\":\"\",\"operational\":1,\"restriction\":\"\"}," +
          "{\"id\":3,\"callsign\":\"K0OFF\",\"latitude\":0,\"longitude\":0,\"city\":\"\",\"group\":\"\",\"internet_node\":\"\",\"mode\":\"YSF/FM\",\"encode\":\"0\",\"decode\":\"\",\"frequency\":147000000,\"offset\":600000,\"description\":\"\",\"power\":\"\",\"operational\":0,\"restriction\":\"CLOSED\"}]";
        RepeaterParsers.Result h = RepeaterParsers.parseHearHamJson(hh);
        check(h.ok() && h.records.size()==3, "hearham parse 3");
        RepeaterRecord h1 = h.records.get(0);
        check(Math.abs(h1.outputMHz-145.27)<1e-6 && Math.abs(h1.offsetMHz()+0.6)<1e-6, "hearham Hz -> MHz, offset");
        check(h1.uplinkTone.equals("100.0") && h1.downlinkTone.equals("100.0") && h1.analogFm && h1.isOnAir() && h1.isOpen(), "hearham tones/status");
        check(h1.notes.contains("Group: IRLP node 1000"), "hearham group note");
        RepeaterRecord h2 = h.records.get(1);
        check(h2.uplinkTone.isEmpty() && !h2.analogFm && h2.modesSummary.equals("DMR CC1"), "hearham DMR colour code is not a tone: "+h2.modesSummary);
        RepeaterRecord h3 = h.records.get(2);
        check(h3.uplinkTone.isEmpty() && h3.analogFm && !h3.isOnAir() && !h3.isOpen() && !h3.hasLocation(), "hearham off-air closed, no location");
        check(!RepeaterParsers.parseHearHamJson("{\"error\":1}").ok(), "hearham non-list rejected");
        check(RepeaterParsers.hearHamTone("D023N").equals("D023N") && RepeaterParsers.hearHamTone("123").equals("123.0") && RepeaterParsers.hearHamTone("B").isEmpty(), "hearham tone forms");

        System.out.println(p+" passed, "+f+" failed"); System.exit(f==0?0:1);
    }
}
