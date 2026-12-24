package org.schabi.newpipe.music;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The music player's genres, and how a song is sorted into one, like Movies sorts films into its
 * categories. Plain Java (no Android), checked on a computer by android/music-test.
 *
 * <p>A song's genre comes from, strongest first: your own choice (long-press → Change genre); a
 * holiday title ("O Holy Night", "Jingle Bell Rock": Christmas, whoever sings it); the genres
 * in a Home Media file's tags; who sings it (a list of well-known artists below); genre words
 * in its title, album, YouTube tags or channel ("hymn", "bluegrass", "symphony"); the names of
 * your playlists that hold it ("country", "hymns", "oldies mix"). Songs with little to go on
 * then take after the other songs by the same artist, and after the playlists they are in (a
 * playlist that is mostly worship makes its unknown songs worship).</p>
 *
 * <p>Whether something is music at all (your playlists also hold sermons and lectures): a
 * Home Media song, an "- Topic" or VEVO channel, "(Official Video)", "Lyrics", a known artist,
 * YouTube's category "Music" once it has played, a song's length; against it: an hour long,
 * "sermon", "lecture", "debate", "podcast", "episode"… and playlists that are mostly talks.</p>
 */
public final class MusicGenres {
    /** Your choice for something that isn't music. */
    public static final String NOT_MUSIC = "none";

    public static final String CHRISTMAS = "christmas";
    public static final String EASTER = "easter";
    public static final String THANKSGIVING = "thanksgiving";
    public static final String HALLOWEEN = "halloween";
    public static final String NEW_YEAR = "newyear";
    public static final String PATRIOTIC = "patriotic";
    public static final String WORSHIP = "worship";
    public static final String HYMNS = "hymns";
    public static final String GOSPEL = "gospel";
    public static final String COUNTRY = "country";
    public static final String FOLK = "folk";
    public static final String OLDIES = "oldies";
    public static final String ROCK = "rock";
    public static final String POP = "pop";
    public static final String HIPHOP = "hiphop";
    public static final String RNB = "rnb";
    public static final String JAZZ = "jazz";
    public static final String CLASSICAL = "classical";
    public static final String INSTRUMENTAL = "instrumental";
    public static final String SOUNDTRACK = "soundtrack";
    public static final String KIDS = "kids";
    public static final String LATIN = "latin";
    public static final String ELECTRONIC = "electronic";
    public static final String OTHER = "other";

    /** A Christmas song's two kinds, each flowing with its own neighbours in a mix. */
    public static final String CHRISTMAS_SACRED = "christmas:sacred";
    public static final String CHRISTMAS_POPULAR = "christmas:popular";

    /** Services whose songs are music by nature (SoundCloud, Bandcamp). */
    private static final Set<Integer> MUSIC_SERVICES = Set.of(1, 4);
    /** The Internet Archive: its sound-only items are mostly radio shows and audiobooks. */
    private static final int ARCHIVE = 6;

    /** A genre: its key, its name, whether it belongs to a holiday, whether it is sacred. */
    public static final class Genre {
        public final String key;
        public final String label;
        public final boolean holiday;
        public final boolean sacred;

        Genre(final String key, final String label, final boolean holiday,
              final boolean sacred) {
            this.key = key;
            this.label = label;
            this.holiday = holiday;
            this.sacred = sacred;
        }
    }

    /** Every genre, in the order the music player lists them. */
    public static final List<Genre> ALL = List.of(
            new Genre(CHRISTMAS, "Christmas", true, false),
            new Genre(EASTER, "Easter", true, true),
            new Genre(THANKSGIVING, "Thanksgiving", true, true),
            new Genre(HALLOWEEN, "Halloween", true, false),
            new Genre(NEW_YEAR, "New Year's", true, false),
            new Genre(PATRIOTIC, "Patriotic", true, false),
            new Genre(WORSHIP, "Worship", false, true),
            new Genre(HYMNS, "Hymns", false, true),
            new Genre(GOSPEL, "Gospel", false, true),
            new Genre(COUNTRY, "Country", false, false),
            new Genre(FOLK, "Folk & bluegrass", false, false),
            new Genre(OLDIES, "Oldies", false, false),
            new Genre(ROCK, "Rock", false, false),
            new Genre(POP, "Pop", false, false),
            new Genre(HIPHOP, "Hip-hop", false, false),
            new Genre(RNB, "R&B & soul", false, false),
            new Genre(JAZZ, "Jazz & blues", false, false),
            new Genre(CLASSICAL, "Classical", false, false),
            new Genre(INSTRUMENTAL, "Instrumental & piano", false, false),
            new Genre(SOUNDTRACK, "Soundtracks", false, false),
            new Genre(KIDS, "Kids", false, false),
            new Genre(LATIN, "Latin", false, false),
            new Genre(ELECTRONIC, "Electronic", false, false),
            new Genre(OTHER, "Other music", false, false));

    private static final Map<String, Integer> INDEX = new HashMap<>();
    private static final Map<String, Genre> BY_KEY = new HashMap<>();

    static {
        for (int i = 0; i < ALL.size(); i++) {
            INDEX.put(ALL.get(i).key, i);
            BY_KEY.put(ALL.get(i).key, ALL.get(i));
        }
    }

    private MusicGenres() {
    }

    public static Genre get(final String key) {
        return BY_KEY.get(key);
    }

    /** "Christmas", "Worship"…; "" for an unknown key. */
    public static String label(final String key) {
        if (CHRISTMAS_SACRED.equals(key)) {
            return "Christmas carols & hymns";
        }
        if (CHRISTMAS_POPULAR.equals(key)) {
            return "Christmas classics";
        }
        final Genre g = BY_KEY.get(key);
        return g == null ? "" : g.label;
    }

    public static boolean isHoliday(final String key) {
        final Genre g = BY_KEY.get(holidayOf(key));
        return g != null && g.holiday;
    }

    /** "christmas" for "christmas:sacred", the key itself otherwise. */
    public static String holidayOf(final String group) {
        final int colon = group.indexOf(':');
        return colon < 0 ? group : group.substring(0, colon);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // What sounds alike: which genres a mix may move between
    //////////////////////////////////////////////////////////////////////////*/

    private static final Map<String, Double> SIMILAR = new HashMap<>();

    private static void similar(final String a, final String b, final double s) {
        SIMILAR.put(a + "|" + b, s);
        SIMILAR.put(b + "|" + a, s);
    }

    static {
        similar(WORSHIP, HYMNS, .8);
        similar(WORSHIP, GOSPEL, .6);
        similar(HYMNS, GOSPEL, .8);
        similar(GOSPEL, COUNTRY, .6);
        similar(GOSPEL, FOLK, .65);
        similar(COUNTRY, FOLK, .7);
        similar(COUNTRY, OLDIES, .45);
        similar(COUNTRY, ROCK, .3);
        similar(COUNTRY, POP, .35);
        similar(FOLK, POP, .45);
        similar(FOLK, OLDIES, .45);
        similar(FOLK, ROCK, .35);
        similar(OLDIES, ROCK, .65);
        similar(OLDIES, POP, .6);
        similar(OLDIES, RNB, .6);
        similar(OLDIES, JAZZ, .4);
        similar(ROCK, POP, .55);
        similar(POP, RNB, .6);
        similar(POP, HIPHOP, .45);
        similar(RNB, HIPHOP, .65);
        similar(POP, ELECTRONIC, .55);
        similar(ROCK, ELECTRONIC, .3);
        similar(HIPHOP, ELECTRONIC, .4);
        similar(JAZZ, RNB, .5);
        similar(JAZZ, CLASSICAL, .35);
        similar(JAZZ, INSTRUMENTAL, .5);
        similar(CLASSICAL, INSTRUMENTAL, .75);
        similar(CLASSICAL, SOUNDTRACK, .7);
        similar(SOUNDTRACK, INSTRUMENTAL, .7);
        similar(WORSHIP, INSTRUMENTAL, .35);
        similar(HYMNS, INSTRUMENTAL, .4);
        similar(HYMNS, CLASSICAL, .45);
        similar(WORSHIP, POP, .35);
        similar(WORSHIP, ROCK, .25);
        similar(WORSHIP, FOLK, .35);
        similar(HYMNS, FOLK, .4);
        similar(KIDS, WORSHIP, .3);
        similar(KIDS, SOUNDTRACK, .35);
        similar(KIDS, POP, .25);
        similar(LATIN, POP, .45);
        similar(LATIN, RNB, .35);
        // holidays (only in their season)
        similar(CHRISTMAS_SACRED, HYMNS, .75);
        similar(CHRISTMAS_SACRED, WORSHIP, .65);
        similar(CHRISTMAS_SACRED, GOSPEL, .55);
        similar(CHRISTMAS_SACRED, CLASSICAL, .55);
        similar(CHRISTMAS_SACRED, INSTRUMENTAL, .5);
        similar(CHRISTMAS_SACRED, FOLK, .4);
        similar(CHRISTMAS_SACRED, KIDS, .35);
        similar(CHRISTMAS_SACRED, CHRISTMAS_POPULAR, .55);
        similar(CHRISTMAS_POPULAR, OLDIES, .6);
        similar(CHRISTMAS_POPULAR, POP, .55);
        similar(CHRISTMAS_POPULAR, JAZZ, .65);
        similar(CHRISTMAS_POPULAR, COUNTRY, .5);
        similar(CHRISTMAS_POPULAR, RNB, .45);
        similar(CHRISTMAS_POPULAR, ROCK, .35);
        similar(CHRISTMAS_POPULAR, FOLK, .4);
        similar(CHRISTMAS_POPULAR, KIDS, .4);
        similar(CHRISTMAS_POPULAR, NEW_YEAR, .5);
        similar(EASTER, HYMNS, .7);
        similar(EASTER, WORSHIP, .7);
        similar(EASTER, GOSPEL, .6);
        similar(THANKSGIVING, HYMNS, .7);
        similar(THANKSGIVING, WORSHIP, .55);
        similar(THANKSGIVING, GOSPEL, .55);
        similar(THANKSGIVING, FOLK, .4);
        similar(HALLOWEEN, SOUNDTRACK, .45);
        similar(HALLOWEEN, ROCK, .35);
        similar(HALLOWEEN, OLDIES, .35);
        similar(HALLOWEEN, KIDS, .35);
        similar(HALLOWEEN, POP, .3);
        similar(NEW_YEAR, OLDIES, .5);
        similar(NEW_YEAR, POP, .5);
        similar(NEW_YEAR, JAZZ, .45);
        similar(PATRIOTIC, COUNTRY, .55);
        similar(PATRIOTIC, HYMNS, .45);
        similar(PATRIOTIC, GOSPEL, .4);
        similar(PATRIOTIC, FOLK, .4);
        similar(PATRIOTIC, OLDIES, .35);
    }

    /**
     * How alike two flow groups sound, 0–1: 1 for the same, about .8 for worship and hymns,
     * .1 for classical and rock. "Other music" is a little like everything.
     */
    public static double similarity(final String a, final String b) {
        if (a.equals(b)) {
            return 1;
        }
        final Double s = SIMILAR.get(a + "|" + b);
        if (s != null) {
            return s;
        }
        if (OTHER.equals(a) || OTHER.equals(b)) {
            return .3;
        }
        return .1;
    }

    /** The group a song flows with in a mix (see {@link MusicSong#flowGroup()}). */
    static String flowGroup(final MusicSong song) {
        if (CHRISTMAS.equals(song.genre)) {
            return isSacred(song) ? CHRISTMAS_SACRED : CHRISTMAS_POPULAR;
        }
        return song.genre;
    }

    private static boolean isSacred(final MusicSong song) {
        if (lookup(SACRED_CAROLS, norm(song.title)) != null) {
            return true;
        }
        final Genre base = BY_KEY.get(song.base);
        return base != null && !base.holiday
                && (base.sacred || CLASSICAL.equals(base.key) || INSTRUMENTAL.equals(base.key));
    }

    /*//////////////////////////////////////////////////////////////////////////
    // What the sorting knows
    //////////////////////////////////////////////////////////////////////////*/

    /** Well-known artists, as they are usually written, by genre. */
    private static final String[][] ARTISTS = {
            {WORSHIP, "Bethel|Brandon Heath|Sixpence None the Richer|Josiah Queen|Benjamin William Hastings|Cochren & Co.|Caskey|Bryan McCleery|Hillsong Worship|Seu Worship|Elevation Worship & Maverick City Music|Bethel Music & Jenn Johnson|Phil Wickham|Jeremy Rosado|Ryan Ellis|Zach Neese|Taylor Leonhardt|Andrew Ripp|Blessing Offor|Jon Foreman|Leanna Crawford|Rhett Walker|Ryan Stevenson|Abbie Gamboa|Forrest Frank|Jonathan Traylor|Tasha Layton|Micah Tyler|Greg Sczebel|Bethel Music Kids|Hillsong Worship & Hillsong Young & Free|Common Hymnal|Mosaic MSC|Elevation Collective|Bethany Music|Victory Worship|Planetboom|Life.Church Worship|Influence Music|North Point Worship|CCV Music|Worship Together|Housefires & Pat Barrett|Gable Price and Friends|Benjamin Hastings|"
                    + "Hillsong|Hillsong UNITED|Hillsong Worship|Hillsong Young & Free|"
                    + "Bethel Music|Elevation Worship|Maverick City Music|Maverick City|"
                    + "Jesus Culture|Passion|UPPERROOM|Vertical Worship|Housefires|"
                    + "Gateway Worship|Planetshakers|Kari Jobe|Cody Carnes|Chris Tomlin|"
                    + "Phil Wickham|Crowder|David Crowder Band|Lauren Daigle|"
                    + "for KING & COUNTRY|Casting Crowns|MercyMe|Third Day|Tenth Avenue North|"
                    + "Newsboys|TobyMac|Matthew West|Zach Williams|Jeremy Camp|"
                    + "Francesca Battistelli|Brandon Lake|Matt Redman|Matt Maher|Chris Renzema|"
                    + "Brooke Ligertwood|Charity Gayle|Don Moen|Paul Baloche|Lenny LeBlanc|"
                    + "Michael W. Smith|Steven Curtis Chapman|Big Daddy Weave|Sidewalk Prophets|"
                    + "Delirious?|Kristian Stanfill|Sean Feucht|We The Kingdom|Anne Wilson|Cain|"
                    + "Danny Gokey|Josh Baldwin|Leeland|Lincoln Brewster|Mandisa|Natalie Grant|"
                    + "Rend Collective|Tasha Cobbs Leonard|Tauren Wells|Unspoken|Chris August|"
                    + "Building 429|Jordan Feliz|I AM THEY|Meredith Andrews|Amy Grant|"
                    + "Twila Paris|Rich Mullins|Keith Green|Sanctus Real|Audio Adrenaline|"
                    + "Jars of Clay|Hillsong Young Free|People & Songs|Red Rocks Worship|"
                    + "Naomi Raine|Chandler Moore|Kim Walker-Smith|Jenn Johnson|Brian Johnson|"
                    + "Steffany Gretzinger|Amanda Cook|Josh Wilson|Ellie Holcomb|Colton Dixon|"
                    + "Integrity Music|Hosanna! Music|Vineyard Worship|Darlene Zschech|"
                    + "Israel Houghton|Kirk Franklin|CeCe Winans|Michael English|Point of Grace|"
                    + "Avalon|Big Daddy Weave|Phillips, Craig & Dean|Jeremy Riddle|Jesus Image|"
                    + "Cory Asbury|Pat Barrett|Bryan & Katie Torwalt|Matt Gilman|Kutless|"
                    + "Hollyn|Jon Reddick|Austin French|Riley Clemmons|Katy Nichole|"
                    + "Ben Fuller|Mac Powell|David Dunn|Laura Story|Kristene DiMarco|"
                    + "Aaron Shust|Jason Gray|Andrew Peterson|Sara Groves|Bebo Norman|"
                    + "Nichole Nordeman|Steven Furtick|Chris Quilala|Tim Hughes|Elevation Rhythm"},
            {HYMNS, "CityAlight|Selah|Sovereign Grace Music|Sovereign Grace|Hymns of Grace|"
                    + "Audrey Assad|Norton Hall Band|HeartSong|Praise Adonai|Keith & Kristyn Getty|Keith Getty|"
                    + "Kristyn Getty|Getty Music|Fernando Ortega|Indelible Grace|Shane & Shane|"
                    + "The Worship Initiative|Matt Boswell|Matt Papa|Reawaken Hymns|Page CXVI|"
                    + "Red Mountain Church|The Tabernacle Choir|Mormon Tabernacle Choir|"
                    + "Chris Rice|Acappella|Glad|The Gettys|Sandra McCracken|Ellie Holcomb|"
                    + "Jordan Kauflin|Bob Kauflin|Hymn Charts|Hymns Triumphant|"
                    + "Austin Stone Worship|Laura Taylor Bloom|Joel Payne"},
            {GOSPEL, "Gaither Vocal Band|Bill Gaither|Bill & Gloria Gaither|Gaither|"
                    + "Gaither Music TV|The Isaacs|Booth Brothers|Ernie Haase & Signature Sound|"
                    + "Ernie Haase|The Cathedrals|The Kingsmen|The Hoppers|"
                    + "The Collingsworth Family|The Nelons|The Inspirations|"
                    + "The Primitive Quartet|The Blackwood Brothers|The Happy Goodmans|"
                    + "The Speers|The Perrys|Karen Peck & New River|Triumphant Quartet|"
                    + "Greater Vision|Legacy Five|Gold City|Brian Free & Assurance|Mark Lowry|"
                    + "Guy Penrod|David Phelps|Lynda Randle|Jessy Dixon|The Crabb Family|"
                    + "Jason Crabb|The Martins|Mahalia Jackson|The Florida Boys|"
                    + "The Statler Brothers Gospel|Jimmy Swaggart|The Chuck Wagon Gang|"
                    + "The Stamps Quartet|The Oak Ridge Quartet|The Bowling Family|"
                    + "Gordon Mote|The Erwins|Tribute Quartet|The Sound|The Kingdom Heirs|"
                    + "The Ruppes|The Down East Boys"},
            {COUNTRY, "Cody Jinks|Zac Brown Band|Hunter Hayes|Travis Denning|Lady Antebellum|Lady A|Brett Eldredge|Russell Dickerson|The Band Perry|The Chicks|Dixie Chicks|Nitty Gritty Dirt Band|Megan Moroney|Corey Kent|Pecos & The Rooftops|Maddie & Tae|Jade Eagleson|Buddy Jewell|Ashley Monroe|Luke Bower|Trevor Drudge|Amos & Margaret Raber|Matt Mason|Josh Meloy|Wilder Woods|Bailey Zimmerman|Ella Langley|Kassi Ashton|Muscadine Bloodline|Flatland Cavalry|Randy Rogers Band|Wade Bowen|Pat Green|Casey Donahew|Aaron Watson|Kevin Fowler|Stoney LaRue|Cross Canadian Ragweed|Reckless Kelly|Granger Smith|Earl Dibbles Jr|Tyler Farr|Justin Moore|Chase Rice|Brantley Gilbert|Colt Ford|Jason Boland|Sunny Sweeney|Brent Cobb|Jamie Lynn Spears|Mo Pitney|Jon Langston|Dylan Scott|Michael Ray|Scotty Hasting|Tracy Lawrence|Billy Ray Cyrus|Lorrie Morgan|Patty Loveless|Mary Chapin Carpenter|Suzy Bogguss|Terri Clark|Deana Carter|Jo Dee Messina|Chris Cagle|Gary LeVox|Emerson Drive|Joe Diffie|Chris Knight|Sean Stemaly|Lathan Warlick|Ernest|Larry Fleet|Drew Parker|Kameron Marlowe|Dillon Carmichael|Ryan Hurd|Cooper Alan|Conner Smith|Restless Road|Tim Montana|Struggle Jennings|Upchurch|Adam Calhoun|Colt Ford|Bubba Sparxxx|Cypress Spring|Hank Williams III|Shooter Jennings|Jessi Colter|David Allan Coe|Johnny Paycheck|Tanya Tucker|Kenny Rogers & Dolly Parton|Waylon Jennings & Willie Nelson|Gene Watson|Moe Bandy|Vern Gosdin|Keith Urban|Little Big Town|Sugarland|Eli Young Band|Gloriana|Thompson Square|Uncle Kracker|Cole Swindell|Walker Hayes|Brian Kelley|"
                    + "Johnny Cash|Willie Nelson|Waylon Jennings|Alan Jackson|George Strait|"
                    + "Alabama|Randy Travis|Garth Brooks|Clay Walker|Cody Johnson|"
                    + "Miranda Lambert|Brad Paisley|Vince Gill|Merle Haggard|Dolly Parton|"
                    + "Kenny Rogers|Reba McEntire|Reba|Tim McGraw|Kenny Chesney|Toby Keith|"
                    + "Luke Combs|Chris Stapleton|Zach Bryan|Morgan Wallen|Parmalee|"
                    + "Uncle Lucius|John Prine|Billy Joe Shaver|Brooks & Dunn|Josh Turner|"
                    + "Hank Williams|Hank Williams Jr.|Patsy Cline|Loretta Lynn|Conway Twitty|"
                    + "Charley Pride|Don Williams|Glen Campbell|The Statler Brothers|"
                    + "The Oak Ridge Boys|Kris Kristofferson|Travis Tritt|Trace Adkins|"
                    + "Blake Shelton|Carrie Underwood|Lainey Wilson|Tyler Childers|"
                    + "Sturgill Simpson|Colter Wall|Jason Aldean|Eric Church|Keith Whitley|"
                    + "Diamond Rio|Rascal Flatts|Lonestar|Collin Raye|Joe Diffie|"
                    + "Mark Chesnutt|Tracy Lawrence|Sammy Kershaw|Cole Swindell|"
                    + "Jo Dee Messina|Lee Brice|Luke Bryan|Thomas Rhett|Dierks Bentley|"
                    + "Old Dominion|Jordan Davis|Riley Green|Jon Pardi|Chris Young|"
                    + "Darius Rucker|Brett Young|Kane Brown|HARDY|Jelly Roll|Warren Zeiders|"
                    + "Bailey Zimmerman|Nate Smith|Morgan Wade|Zach Top|Whiskey Myers|"
                    + "Turnpike Troubadours|Ian Munsick|Charles Wesley Godwin|Shenandoah|"
                    + "Restless Heart|Little Texas|Tracy Byrd|Mark Wills|Clint Black|"
                    + "Marty Robbins|Buck Owens|George Jones|Tammy Wynette|Porter Wagoner|"
                    + "Roger Miller|Jim Reeves|Eddy Arnold|Ernest Tubb|Bob Wills|Ray Price|"
                    + "Jerry Reed|Ronnie Milsap|The Judds|Wynonna Judd|Martina McBride|"
                    + "Faith Hill|Shania Twain|Lee Ann Womack|Trisha Yearwood|Sara Evans|"
                    + "Gretchen Wilson|Big & Rich|Montgomery Gentry|Craig Morgan|Rodney Atkins|"
                    + "David Lee Murphy|Neal McCoy|John Michael Montgomery|John Anderson|"
                    + "Ricky Van Shelton|Steve Wariner|Dwight Yoakam|Hal Ketchum|Aaron Tippin|"
                    + "Easton Corbin|William Michael Morgan|Jamey Johnson|Chris LeDoux|"
                    + "Ned LeDoux|Corb Lund|Ian Tyson|Kip Moore|Brothers Osborne|Midland|"
                    + "Ashley McBryde|Kacey Musgraves|Maren Morris|Carly Pearce|Gabby Barrett|"
                    + "Kelsea Ballerini|Lauren Alaina|Billy Currington|Gary Allan|Joe Nichols|"
                    + "Josh Ross|Scotty McCreery|Dan + Shay|Florida Georgia Line|Sam Hunt|"
                    + "Hootie & the Blowfish|Jake Owen|Chris Janson|Mitchell Tenpenny|"
                    + "Parker McCollum|Koe Wetzel|Treaty Oak Revival|Shaboozey|Post Malone & "
                    + "Morgan Wallen|Oliver Anthony|Jamey Johnson|Highway 101|Sawyer Brown|"
                    + "Mark Collie|Doug Stone|Clay Walker|George Ducas|Bryan White|"
                    + "Tracy Chapman"},
            {FOLK, "The Lumineers|Mumford & Sons|The Head and the Heart|Lord Huron|The Avett Brothers|Trampled by Turtles|Wyatt Flores|Hayes Carll|Shane Smith & the Saints|49 Winchester|Ole 60|Kaitlin Butts|Sierra Ferrell|Nickel Creek|Bright Eyes|Fleet Foxes|Iron & Wine|"
                    + "Alison Krauss|Alison Krauss & Union Station|Union Station|The Cox Family|"
                    + "Alison Krauss & The Cox Family|Ricky Skaggs|Ralph Stanley|Bill Monroe|"
                    + "Flatt & Scruggs|Gillian Welch|Nickel Creek|Punch Brothers|Sierra Hull|"
                    + "Billy Strings|Del McCoury|Rhonda Vincent|Doc Watson|The Seldom Scene|"
                    + "Old Crow Medicine Show|The SteelDrivers|Chris Thile|Sarah Jarosz|"
                    + "Molly Tuttle|Tony Rice|Jerry Douglas|The Infamous Stringdusters|"
                    + "Greensky Bluegrass|Yonder Mountain String Band|The Gibson Brothers|"
                    + "Dailey & Vincent|The Grascals|Mumford & Sons|The Lumineers|Lord Huron|"
                    + "The Avett Brothers|Fleet Foxes|Bon Iver|Iron & Wine|The Oh Hellos|"
                    + "Penny & Sparrow|JOHNNYSWIM|The Paper Kites|Bob Dylan|John Denver|"
                    + "Gordon Lightfoot|Joni Mitchell|The Head and the Heart|Caamp|Noah Kahan|"
                    + "Gregory Alan Isakov|The Decemberists|The Civil Wars|Watchhouse|"
                    + "Mandolin Orange|The Milk Carton Kids|First Aid Kit|Josh Garrels|"
                    + "Ben Rector|Judah & the Lion|The Steel Wheels|Trampled by Turtles|"
                    + "Hollow Coves|Bear's Den|Ben Howard|José González|Nick Drake|"
                    + "Simon & Garfunkel|Peter, Paul and Mary|The Kingston Trio|"
                    + "The Highwaymen|Emmylou Harris|Jason Isbell|Sierra Ferrell|"
                    + "Charley Crockett|Hiss Golden Messenger|Shovels & Rope|Darlingside|"
                    + "Kaleo|Rhiannon Giddens|Mipso|The Petersens|Dan Tyminski|"
                    + "The Stanley Brothers|Jim & Jesse|The Osborne Brothers|J.D. Crowe|"
                    + "Tony Trischka|Bela Fleck|Earl Scruggs|Lester Flatt"},
            {OLDIES, "Blood, Sweat & Tears|The Monkees|"
                    + "Elvis Presley|Elvis|The Beatles|The Beach Boys|Bee Gees|Billy Joel|"
                    + "Elton John|ABBA|Eagles|Fleetwood Mac|Chicago|Journey|Boston|Foreigner|"
                    + "Toto|Hall & Oates|Daryl Hall & John Oates|Boz Scaggs|Player|Dobie Gray|"
                    + "Bill Withers|Mama Cass|The Mamas & The Papas|Laura Branigan|"
                    + "The Temptations|Four Tops|The Supremes|Diana Ross|Marvin Gaye|"
                    + "Stevie Wonder|Creedence Clearwater Revival|The Monkees|Buddy Holly|"
                    + "Chuck Berry|Roy Orbison|Frankie Valli|Frankie Valli & The Four Seasons|"
                    + "The Four Seasons|Neil Diamond|Carpenters|The Carpenters|Bread|America|"
                    + "Jim Croce|Barry Manilow|Lionel Richie|Commodores|Phil Collins|Genesis|"
                    + "Kenny Loggins|Huey Lewis & The News|Huey Lewis|Cyndi Lauper|Rick Astley|"
                    + "Tears for Fears|Def Leppard|ZZ Top|Bon Jovi|Queen|Earth, Wind & Fire|"
                    + "Kool & The Gang|The Police|Men at Work|Dire Straits|Steely Dan|"
                    + "The Doobie Brothers|Electric Light Orchestra|ELO|The Cars|Bryan Adams|"
                    + "Michael Jackson|The Jackson 5|Madonna|Whitney Houston|Prince|"
                    + "Aretha Franklin|Otis Redding|Sam Cooke|Ray Charles|"
                    + "The Righteous Brothers|Ben E. King|The Drifters|The Platters|"
                    + "The Everly Brothers|Ricky Nelson|Del Shannon|The Shirelles|The Ronettes|"
                    + "The Hollies|The Kinks|The Who|The Rolling Stones|Led Zeppelin|"
                    + "Pink Floyd|Lynyrd Skynyrd|The Doors|Jimi Hendrix|Janis Joplin|Santana|"
                    + "Van Morrison|Tom Petty|Tom Petty and the Heartbreakers|"
                    + "Bruce Springsteen|John Mellencamp|Bob Seger|Styx|REO Speedwagon|"
                    + "Kansas|Heart|Pat Benatar|Joan Jett|Blondie|The Bangles|The Go-Go's|"
                    + "Duran Duran|a-ha|Wham!|George Michael|Culture Club|Survivor|Europe|"
                    + "Loverboy|Night Ranger|Air Supply|Christopher Cross|Michael McDonald|"
                    + "Olivia Newton-John|Captain & Tennille|Carole King|Don McLean|"
                    + "Harry Chapin|Seals & Crofts|The Guess Who|Bachman-Turner Overdrive|"
                    + "Three Dog Night|The Turtles|The Association|The Byrds|The Box Tops|"
                    + "The Zombies|The Animals|Herman's Hermits|Petula Clark|"
                    + "Dusty Springfield|Nancy Sinatra|Tommy James & The Shondells|"
                    + "The Archies|Sly & The Family Stone|Smokey Robinson|"
                    + "Martha & The Vandellas|The Isley Brothers|The O'Jays|The Spinners|"
                    + "The Stylistics|Al Green|Barry White|Donna Summer|Gloria Gaynor|"
                    + "Village People|KC & The Sunshine Band|Chic|Rod Stewart|Cheap Trick|"
                    + "Jackson Browne|Linda Ronstadt|Stevie Nicks|Steve Miller Band|"
                    + "Bad Company|Foghat|Thin Lizzy|Deep Purple|AC/DC|Van Halen|Aerosmith|"
                    + "KISS|The Romantics|The Knack|The Pretenders|INXS|Simple Minds|"
                    + "The Outfield|Asia|David Bowie|Billy Idol|Eurythmics|Naked Eyes|"
                    + "Soft Cell|The Human League|Talking Heads|The B-52's|Devo|"
                    + "Men Without Hats|A Flock of Seagulls|Dexys Midnight Runners|Toni Basil|"
                    + "Bonnie Tyler|Sheena Easton|Kim Carnes|Juice Newton|The Pointer Sisters|"
                    + "Tina Turner|Cher|Sonny & Cher|The 5th Dimension|The Partridge Family|"
                    + "The Osmonds|Donny Osmond|Boney M.|Neil Sedaka|Paul Anka|Bobby Darin|"
                    + "Frankie Avalon|Connie Francis|Brenda Lee|Sweet|Mungo Jerry|"
                    + "Norman Greenbaum|The Grass Roots|Tommy Roe|Bobby Vee|"
                    + "The Lovin' Spoonful|The Young Rascals|The Buckinghams|Gary Puckett|"
                    + "Classics IV|The Cowsills|Simon & Garfunkel|Cat Stevens|James Taylor|"
                    + "Neil Young|Crosby, Stills, Nash & Young|Paul McCartney|"
                    + "Wings|John Lennon|George Harrison|Ringo Starr|The Moody Blues|"
                    + "Procol Harum|Jethro Tull|Supertramp|The Alan Parsons Project|Rush|"
                    + "Yes|Peter Gabriel|Sting|Mark Knopfler|Eric Clapton|Cream|"
                    + "The Allman Brothers Band|Marshall Tucker Band|Charlie Daniels Band|"
                    + "Kenny Rogers & The First Edition|Gerry Rafferty|Looking Glass|"
                    + "Ambrosia|Little River Band|Firefall|Pablo Cruise|Robbie Dupree|"
                    + "Rupert Holmes|Starship|Jefferson Starship|The Monkees|David Hasselhoff|"
                    + "Shakin' Stevens|Bobby Helms|Darlene Love|Andy Williams|Perry Como"},
            {ROCK, "Highly Suspect|Badflower|Motionless In White|A Day To Remember|Fuel|Crossfade|Sublime|The Wallflowers|The Black Crowes|The All-American Rejects|Smash Mouth|Trapt|Marilyn Manson|Rob Zombie|Extreme|Blue October|10 Years|Avenged Sevenfold|Pierce The Veil|Boys Like Girls|All Time Low|Neon Trees|R.E.M.|Pixies|Snow Patrol|The Cure|Modest Mouse|Death Cab for Cutie|Dave Matthews Band|Catfish and the Bottlemen|Barns Courtney|Kodaline|Everlast|Harvey Danger|Ram Jam|Toploader|Time is Dead|Eliza & The Delusionals|Mazzy Star|Tame Impala|Gorillaz|The Goo Goo Dolls|Kenny Wayne Shepherd|Machine Gun Kelly|Bring Me the Horizon|Asking Alexandria|Of Mice & Men|Memphis May Fire|Ice Nine Kills|Slaughter to Prevail|Bad Omens|Dayseeker|Spiritbox|Parkway Drive|Bullet for My Valentine|Killswitch Engage|Lamb of God|Mastodon|Gojira|Korn|Limp Bizkit|Deftones|Mudvayne|Static-X|Drowning Pool|P.O.D.|Saliva|Nonpoint|Taproot|Sick Puppies|Egypt Central|Art of Dying|Pop Evil|Royal Bliss|Black Stone Cherry|Shaman's Harvest|Nothing More|Dirty Honey|The Warning|Weathers|Arctic Monkeys|Vampire Weekend|Phoenix|Silversun Pickups|Cage The Elephant|Grouplove|Young the Giant|The Neighbourhood|Mother Mother|Arcade Fire|LCD Soundsystem|Interpol|Yeah Yeah Yeahs|The Shins|Spoon|Wilco|Rage Against The Machine|The Smiths|Joy Division|New Order|The Clash|Ramones|Sex Pistols|The Replacements|Hüsker Dü|Sonic Youth|Dinosaur Jr.|Weezer|Hole|Bikini Kill|Sleater-Kinney|The Strokes|The Vines|Kaiser Chiefs|Franz Ferdinand|Bloc Party|The Kooks|The Fratellis|Razorlight|The Hives|Wolf Alice|Nothing But Thieves|Royal Blood|IDLES|Fontaines D.C.|Turnstile|Ghost|Sleep Token|Seether|Hinder|Theory of a Deadman|Shinedown|Breaking Benjamin|Starset|Skillet|"
                    + "Green Day|Foo Fighters|Nirvana|Linkin Park|Imagine Dragons|Bad Wolves|"
                    + "Manchester Orchestra|The Killers|Muse|Arctic Monkeys|"
                    + "Red Hot Chili Peppers|Pearl Jam|3 Doors Down|Creed|Nickelback|"
                    + "Breaking Benjamin|Skillet|Switchfoot|NEEDTOBREATHE|"
                    + "Five Finger Death Punch|Shinedown|Disturbed|Three Days Grace|Seether|"
                    + "Chevelle|Papa Roach|Daughtry|Lifehouse|Matchbox Twenty|Goo Goo Dolls|"
                    + "Third Eye Blind|Counting Crows|Oasis|Radiohead|Weezer|"
                    + "The White Stripes|The Black Keys|Kings of Leon|The Strokes|blink-182|"
                    + "Sum 41|Fall Out Boy|My Chemical Romance|Paramore|Evanescence|"
                    + "Thousand Foot Krutch|Red|Relient K|Petra|dc Talk|Stryper|"
                    + "Demon Hunter|August Burns Red|The National|The War on Drugs|"
                    + "Cage the Elephant|Greta Van Fleet|Royal Blood|Ghost|Metallica|"
                    + "Iron Maiden|Slipknot|System of a Down|Rage Against the Machine|Tool|"
                    + "Alice in Chains|Soundgarden|Stone Temple Pilots|Bush|Collective Soul|"
                    + "The Cranberries|No Doubt|The Smashing Pumpkins|Incubus|Staind|"
                    + "Godsmack|Hoobastank|Puddle of Mudd|Our Lady Peace|The Calling|"
                    + "Vertical Horizon|Hinder|Starset|Bring Me The Horizon|Sleep Token|"
                    + "The Pretty Reckless|Halestorm|In This Moment|Bad Omens|"
                    + "Falling In Reverse|The Offspring|Social Distortion|Rise Against|"
                    + "Audioslave|Velvet Revolver|Guns N' Roses|Mötley Crüe|Poison|"
                    + "Whitesnake|Scorpions|Ozzy Osbourne|Black Sabbath|Judas Priest|Dio|"
                    + "Megadeth|Slayer|Pantera|Sabaton|Nightwish|U2|Queens of the Stone Age|"
                    + "Jack White|Gary Clark Jr.|Rival Sons|The Struts|Bastille|"
                    + "Twenty One Pilots|Panic! At The Disco|AJR|Fitz and the Tantrums|"
                    + "Young the Giant|Portugal. The Man|Walk the Moon|X Ambassadors|"
                    + "American Authors|The Score|Unlike Pluto|Hozier|Tom Morello|"
                    + "Theory of a Deadman|Sevendust|Alter Bridge|Mammoth WVH|Spiritbox|"
                    + "Architects|Wage War|I Prevail|Ice Nine Kills|Knocked Loose|"
                    + "Underoath|Anberlin|Emery|House of Heroes|Family Force 5|Flyleaf"},
            {POP, "Avril Lavigne|Melanie Martinez|Mike Posner|Tove Lo|Seal|lovelytheband|Nelly Furtado|Natalie Imbruglia|Alessia Cara|John Newman|JVKE|Djo|Capital Cities|Corinne Bailey Rae|MAGIC!|Omi|Sean Kingston|Aqua|Benny Blanco|Marc Cohn|Mac DeMarco|The Cardigans|Tai Verdes|flora cash|charlieonnafriday|Frances Forever|M83|Shaggy|Of Monsters And Men|Ocean Alley|Daley|Powfu|Benson Boone|Teddy Swims|Alex Warren|Sombr|Myles Smith|Zach Seabaugh|Ricky Montgomery|Lizzy McAlpine|Laufey|Chappell Roan|Olivia Dean|RAYE|Mae Stephens|Jung Kook|BTS|BLACKPINK|NewJeans|Stray Kids|TWICE|Peach Pit|Hippo Campus|Surfaces|Rex Orange County|Cavetown|Dominic Fike|Still Woozy|Clairo|beabadoobee|mxmtoon|girl in red|Boy Pablo|Men I Trust|Sam Fender|Tom Grennan|Rag'n'Bone Man|LANY|Quinn XCII|Chelsea Cutler|Jeremy Zucker|Alexander 23|Ruel|Dean Lewis|NIKI|Keshi|88rising|Rich Brian|Joji|LAUV|Gnash|Shawn Mendes|Charlie Puth|OneRepublic|Train|Plain White T's|Gym Class Heroes|Cobra Starship|3OH!3|Hot Chelle Rae|Fun.|The Wanted|Olly Murs|Jason Derulo|Flo Rida|Pitbull|Akon|T-Pain|Taio Cruz|Iyaz|Jay Sean|Kesha|LMFAO|Far East Movement|Owl City|Carly Rae Jepsen|Ellie Goulding|Bebe Rexha|Anne-Marie|Rita Ora|Jess Glynne|Little Mix|Fifth Harmony|Hailee Steinfeld|Madison Beer|Ava Max|Bazzi|Lewis Capaldi|Gotye|Kimbra|Lorde|Vance Joy|Hozier|James Bay|George Ezra|Tom Odell|Passenger|"
                    + "Coldplay|Bruno Mars|Adele|The Weeknd|Taylor Swift|Ed Sheeran|Keane|d4vd|"
                    + "OneRepublic|Maroon 5|Justin Bieber|Billie Eilish|Harry Styles|Dua Lipa|"
                    + "Sia|Lady Gaga|Katy Perry|Rihanna|Shawn Mendes|Lewis Capaldi|Sam Smith|"
                    + "Ellie Goulding|Passenger|James Bay|Tom Odell|Vance Joy|Gotye|fun.|"
                    + "Lorde|Ariana Grande|Selena Gomez|Miley Cyrus|Demi Lovato|"
                    + "Jonas Brothers|One Direction|Niall Horan|Camila Cabello|Charlie Puth|"
                    + "Meghan Trainor|Olivia Rodrigo|Sabrina Carpenter|Doja Cat|Post Malone|"
                    + "Lizzo|Halsey|Benson Boone|Teddy Swims|Tate McRae|Gracie Abrams|"
                    + "Conan Gray|Lauv|Alec Benjamin|Jeremy Zucker|Joji|Rex Orange County|"
                    + "The 1975|The Script|James Arthur|Calum Scott|Dean Lewis|Tones and I|"
                    + "Hailee Steinfeld|Zara Larsson|Clean Bandit|Rag'n'Bone Man|George Ezra|"
                    + "Jason Mraz|John Mayer|Gavin DeGraw|Train|The Fray|Daniel Powter|"
                    + "James Blunt|Natasha Bedingfield|Kelly Clarkson|P!nk|Pink|"
                    + "Christina Aguilera|Britney Spears|*NSYNC|Backstreet Boys|Spice Girls|"
                    + "Destiny's Child|Mariah Carey|Celine Dion|Amy Winehouse|Duffy|"
                    + "Paolo Nutini|Owl City|Carly Rae Jepsen|Lana Del Rey|"
                    + "Florence + The Machine|The Neighbourhood|Cigarettes After Sex|Wallows|"
                    + "Glass Animals|Foster The People|MGMT|Two Door Cinema Club|"
                    + "Amy Shark|Ariana Grande|Shakira|Jessie J|Sara Bareilles|"
                    + "Ingrid Michaelson|Colbie Caillat|Michelle Branch|Vanessa Carlton|"
                    + "Five for Fighting|Howie Day|Matt Nathanson|Andy Grammer|Phillip Phillips|"
                    + "Gabrielle Aplin|Birdy|Lewis Capaldi|Ruth B.|Billy Raffoul|"
                    + "Mimi Webb|JP Saxe|Sasha Alex Sloan|Chord Overstreet|Ben Platt|"
                    + "Jordan Smith|Pentatonix|Michael Bublé|Josh Groban|Il Divo|"
                    + "Andrea Bocelli|Sarah McLachlan|Enya|Norah Jones|Harry Connick Jr."},
            {HIPHOP, "Russ|The Kid Laroi|$uicideboy$|Rod Wave|Toosii|Dax|YNW Melly|Tory Lanez|Lil Peep|King Von|Coolio|Wiz Khalifa|Quando Rondo|A$AP Rocky|A Boogie Wit da Hoodie|Lil' Troy|Rob $tone|Richdanfamous|Nappy Roots|Lil Tjay|Joyner Lucas|Denzel Curry|Biz Markie|Afroman|House of Pain|Sage The Gemini|YFN Lucci|Roddy Ricch|Playboi Carti|Lil Durk|Yelawolf|NLE Choppa|Moneybagg Yo|Lil Uzi Vert|Gunna|Young Thug|Lil Yachty|Lil Tecca|Trippie Redd|Ski Mask the Slump God|Kodak Black|DaBaby|Megan Thee Stallion|Cardi B|Lil Mosey|Blueface|Tyga|Big Sean|Meek Mill|Rick Ross|Wale|Fabolous|Gucci Mane|Waka Flocka Flame|2 Chainz|Migos|Offset|Quavo|Takeoff|Metro Boomin|Kevin Gates|Boosie Badazz|NBA YoungBoy|YoungBoy Never Broke Again|Lil Skies|Jack Harlow|Hopsin|Tech N9ne|Token|Witt Lowry|Mike Shinoda|Chris Webby|Futuristic|Tom MacDonald|Caitlynne Curtis|Mac Lethal|Atmosphere|Aesop Rock|MF DOOM|Nas|Mobb Deep|Wu-Tang Clan|Method Man|Busta Rhymes|DMX|Ja Rule|Mase|Puff Daddy|Diddy|Bone Thugs-N-Harmony|Warren G|Nate Dogg|Xzibit|Cypress Hill|Naughty by Nature|Salt-N-Pepa|LL Cool J|A Tribe Called Quest|De La Soul|The Fugees|Mos Def|Common|Talib Kweli|Kid Ink|Iann Dior|Lil Nas X|24kGoldn|Polo G|Lil Baby|Pop Smoke|Fivio Foreign|Central Cee|Dave|Stormzy|Skepta|Little Simz|Kenny Mason|JID|EarthGang|Baby Keem|Vince Staples|ScHoolboy Q|Ab-Soul|Isaiah Rashad|Smino|Saba|Noname|Freddie Gibbs|Benny the Butcher|Westside Gunn|Conway the Machine|"
                    + "Lecrae|NF|Andy Mineo|KB|Trip Lee|Tedashii|Social Club Misfits|Hulvey|"
                    + "Eminem|Drake|Kendrick Lamar|Kanye West|JAY-Z|2Pac|Tupac|"
                    + "The Notorious B.I.G.|Snoop Dogg|Travis Scott|J. Cole|Macklemore|"
                    + "Logic|116|Reach Records|Derek Minor|Propaganda|Flame|Gawvi|Wande|"
                    + "Aha Gazelle|nobigdyl.|1K Phew|Run-DMC|Beastie Boys|Dr. Dre|Ice Cube|"
                    + "OutKast|Missy Elliott|Lil Wayne|Nicki Minaj|Future|21 Savage|"
                    + "Lil Baby|Polo G|Juice WRLD|XXXTENTACION|Mac Miller|Tyler, The Creator|"
                    + "Childish Gambino|Chance the Rapper|Kid Cudi|50 Cent|Nelly|Ludacris|T.I.|"
                    + "Lil Nas X|Jack Harlow|Doechii|Tobe Nwigwe|Bizzle|Canon|Andy Mineo|"
                    + "Swoope|Steven Malcolm|Gemstones|Dee-1|Jon Keith|Hollywood Undead"},
            {RNB, "Sade|Donell Jones|Heatwave|Ginuwine|Jagged Edge|112|Dru Hill|Joe|Avant|Tank|Tyrese|Mario|Omarion|B2K|Trey Songz|Jeremih|Miguel|PARTYNEXTDOOR|6LACK|Kehlani|Tinashe|Ari Lennox|Lucky Daye|Victoria Monét|Muni Long|Coco Jones|Tems|Wizkid|Burna Boy|Rema|Ayra Starr|CKay|Fireboy DML|Davido|"
                    + "Usher|Alicia Keys|John Legend|Beyoncé|Frank Ocean|SZA|H.E.R.|"
                    + "Daniel Caesar|Leon Bridges|Ne-Yo|Chris Brown|Bryson Tiller|Khalid|"
                    + "Giveon|Brent Faiyaz|Jhené Aiko|Summer Walker|Lauryn Hill|Erykah Badu|"
                    + "D'Angelo|Maxwell|Boyz II Men|TLC|En Vogue|Janet Jackson|Anita Baker|"
                    + "Luther Vandross|Babyface|Toni Braxton|Mary J. Blige|Aaliyah|Brandy|"
                    + "Monica|Keith Sweat|Jodeci|New Edition|Bobby Brown|Jill Scott|"
                    + "India.Arie|Musiq Soulchild|Anthony Hamilton|Lalah Hathaway|"
                    + "Donny Hathaway|Bill Withers Jr.|Jon Batiste|Michael Kiwanuka|"
                    + "Charles Bradley|Sharon Jones|Raphael Saadiq|Ella Mai|Snoh Aalegra"},
            {JAZZ, "Frank Sinatra|Ella Fitzgerald|Louis Armstrong|Nat King Cole|Dean Martin|"
                    + "Bing Crosby|Tony Bennett|Diana Krall|Miles Davis|John Coltrane|"
                    + "Dave Brubeck|Duke Ellington|Count Basie|Glenn Miller|Chet Baker|"
                    + "B.B. King|Muddy Waters|Etta James|Billie Holiday|Vince Guaraldi|"
                    + "Vince Guaraldi Trio|Sammy Davis Jr.|Peggy Lee|Sarah Vaughan|"
                    + "Nina Simone|Herbie Hancock|Thelonious Monk|Charlie Parker|"
                    + "Benny Goodman|Stan Getz|Oscar Peterson|Bill Evans|Wes Montgomery|"
                    + "Kenny G|Boney James|Dave Koz|Chris Botti|Jamie Cullum|Gregory Porter|"
                    + "Cécile McLorin Salvant|Postmodern Jukebox|The Manhattan Transfer|"
                    + "Stevie Ray Vaughan|John Lee Hooker|Howlin' Wolf|Robert Johnson|"
                    + "Buddy Guy|Joe Bonamassa|Keb' Mo'|Taj Mahal|Albert King|Freddie King|"
                    + "Ray LaMontagne|Frank Sinatra Jr.|"
                    + "Rosemary Clooney|Doris Day|Judy Garland|Mel Tormé|Johnny Mathis|"
                    + "Eartha Kitt|The Andrews Sisters|Louis Prima|Cab Calloway|Fats Waller|"
                    + "Django Reinhardt|Art Blakey|Cannonball Adderley|Sonny Rollins|"
                    + "Herb Alpert|Quincy Jones|Al Jarreau|George Benson|Pat Metheny|"
                    + "Spyro Gyra|The Rippingtons|Fourplay|Bob James|David Sanborn"},
            {CLASSICAL, "Johann Sebastian Bach|J.S. Bach|Bach|Mozart|Wolfgang Amadeus Mozart|"
                    + "Beethoven|Ludwig van Beethoven|Chopin|Frédéric Chopin|Vivaldi|"
                    + "Antonio Vivaldi|Debussy|Claude Debussy|Tchaikovsky|"
                    + "Pyotr Ilyich Tchaikovsky|Handel|George Frideric Handel|Haydn|"
                    + "Joseph Haydn|Schubert|Franz Schubert|Brahms|Johannes Brahms|Liszt|"
                    + "Franz Liszt|Mendelssohn|Felix Mendelssohn|Dvořák|Antonín Dvořák|Grieg|"
                    + "Edvard Grieg|Rachmaninoff|Sergei Rachmaninoff|Ravel|Maurice Ravel|Satie|"
                    + "Erik Satie|Pachelbel|Johann Pachelbel|Puccini|Giacomo Puccini|Verdi|"
                    + "Giuseppe Verdi|Wagner|Richard Wagner|Johann Strauss II|Richard Strauss|"
                    + "Mahler|Gustav Mahler|Elgar|Edward Elgar|Holst|Gustav Holst|Sibelius|"
                    + "Jean Sibelius|Prokofiev|Sergei Prokofiev|Shostakovich|"
                    + "Dmitri Shostakovich|Stravinsky|Igor Stravinsky|Saint-Saëns|"
                    + "Camille Saint-Saëns|Fauré|Gabriel Fauré|Bizet|Georges Bizet|Rossini|"
                    + "Gioachino Rossini|Paganini|Niccolò Paganini|Schumann|Robert Schumann|"
                    + "Telemann|Purcell|Henry Purcell|Monteverdi|Palestrina|Allegri|"
                    + "Gregorio Allegri|Thomas Tallis|William Byrd|Corelli|Arcangelo Corelli|"
                    + "Albinoni|Tomaso Albinoni|Boccherini|Offenbach|Smetana|Borodin|"
                    + "Mussorgsky|Rimsky-Korsakov|Khachaturian|Aaron Copland|Samuel Barber|"
                    + "George Gershwin|Leonard Bernstein|Ralph Vaughan Williams|Arvo Pärt|"
                    + "John Rutter|Eric Whitacre|Morten Lauridsen|Karl Jenkins|Ola Gjeilo|"
                    + "Max Richter|Yo-Yo Ma|Itzhak Perlman|Lang Lang|Hilary Hahn|André Rieu|"
                    + "London Symphony Orchestra|Berliner Philharmoniker|"
                    + "Wiener Philharmoniker|Royal Philharmonic Orchestra|"
                    + "Academy of St Martin in the Fields|Choir of King's College, Cambridge|"
                    + "The King's Singers|VOCES8|Tenebrae|The Sixteen|Stile Antico|"
                    + "Vladimir Horowitz|Glenn Gould|Martha Argerich|Daniel Barenboim|"
                    + "Herbert von Karajan|Leonard Slatkin|Gustavo Dudamel|Anne-Sophie Mutter|"
                    + "Joshua Bell|Jacqueline du Pré|Mstislav Rostropovich|Andrés Segovia|"
                    + "Philharmonia Orchestra|Boston Symphony Orchestra|"
                    + "Chicago Symphony Orchestra|New York Philharmonic|Halidon Music|"
                    + "Classical Tunes|Rousseau|Valentina Lisitsa|Khatia Buniatishvili"},
            {INSTRUMENTAL, "The Piano Guys|2CELLOS|Ludovico Einaudi|Yiruma|Brian Crain|"
                    + "George Winston|Jim Brickman|Kevin Kern|Peder B. Helland|"
                    + "Soothing Relaxation|Lofi Girl|Chillhop Music|Relaxing White Noise|"
                    + "Yellow Brick Cinema|Meditation Relax Music|"
                    + "Paul Cardall|Jervis Campbell|Carol Tornquist|Jacob's Piano|"
                    + "Joel Sandberg|Dan Musselman|Peaceful Piano|David Nevue|"
                    + "Michele McLaughlin|Kyle Landry|Patrik Pietschmann|"
                    + "Kassia|Marcus Warner|Tommee Profitt|"
                    + "Steven Sharp Nelson|Jon Schmidt|Taylor Davis|Lindsey Stirling|"
                    + "Vitamin String Quartet|Brooklyn Duo|ThePianoGuys|Sleepy Fish|"
                    + "Philanthrope|Idealism|Kupla|Aso|Tomppabeats|Nujabes|Bonobo|"
                    + "Tycho|Hammock|Explosions in the Sky|Sigur Rós|Ólafur Arnalds|"
                    + "Nils Frahm|Hania Rani|Johann Johannsson|Dustin O'Halloran|"
                    + "Balmorhea|A Winged Victory for the Sullen|Brian Eno|Moby"},
            {SOUNDTRACK, "Titanic|Michael Abels|Hamilton|Encanto Cast|Moana Cast|Frozen Cast|The Lion King Cast|Les Misérables Cast|"
                    + "Hans Zimmer|John Williams|Howard Shore|Michael Giacchino|"
                    + "Ennio Morricone|James Horner|Alan Silvestri|Ramin Djawadi|"
                    + "Thomas Newman|Danny Elfman|Alexandre Desplat|Joe Hisaishi|"
                    + "Nobuo Uematsu|Koji Kondo|Harry Gregson-Williams|John Powell|"
                    + "Klaus Badelt|Ludwig Göransson|Jeremy Soule|Bear McCreary|"
                    + "Hildur Guðnadóttir|Trevor Morris|Clint Mansell|Vangelis|"
                    + "Basil Poledouris|Jerry Goldsmith|James Newton Howard|Randy Newman|"
                    + "Alan Menken|Lin-Manuel Miranda|Justin Hurwitz|Nicholas Britell|"
                    + "Craig Armstrong|Gustavo Santaolalla|Austin Wintory|Christopher Tin|"
                    + "Lorne Balfe|Junkie XL|Tom Holkenborg|Henry Jackman|Brian Tyler|"
                    + "Steve Jablonsky|Two Steps From Hell|Thomas Bergersen|Audiomachine|"
                    + "Immediate Music|Ivan Torrent|Really Slow Motion|Epic Score|"
                    + "Gareth Coker|Darren Korb|Toby Fox|Lena Raine|C418|Martin O'Donnell|"
                    + "Mick Gordon|Yoko Shimomura|Yasunori Mitsuda|Akira Yamaoka|"
                    + "Patrick Doyle|Rachel Portman|Dario Marianelli|John Barry|"
                    + "Elmer Bernstein|Maurice Jarre|Bernard Herrmann|Max Steiner|"
                    + "Kristen Anderson-Lopez|The Greatest Showman Cast|Hamilton Cast|"
                    + "Original Broadway Cast|London Music Works|The City of Prague "
                    + "Philharmonic Orchestra|Disney Studio Chorus|Kevin Penkin"},
            {KIDS, "VeggieTales|Super Simple Songs|Cocomelon|The Wiggles|Raffi|Pinkfong|"
                    + "Little Baby Bum|Sesame Street|Hillsong Kids|Yancy|Go Fish|"
                    + "Seeds Family Worship|Slugs & Bugs|Rain for Roots|Wee Sing|Psalty|"
                    + "Cedarmont Kids|The Donut Man|Kidz Bop|Daniel Tiger|Bob the Tomato|"
                    + "Larry the Cucumber|Bible Songs for Kids|Saddleback Kids|"
                    + "Twinkle Twinkle Little Rock Star|Blippi|Ms Rachel|Songs for Littles|"
                    + "Laurie Berkner|The Learning Station|Mother Goose Club|"
                    + "Toddler Fun Learning|Dave and Ava|ChuChu TV|Bounce Patrol|"
                    + "Jack Hartmann|Scratch Garden|Have Fun Teaching|Adventures in Odyssey|"
                    + "Owl City Kids|Kids Praise|Jana Alayra|Big Idea"},
            {LATIN, "Bad Bunny|Shakira|J Balvin|Daddy Yankee|Luis Fonsi|Marc Anthony|"
                    + "Romeo Santos|Enrique Iglesias|Ricky Martin|Juanes|Carlos Vives|"
                    + "Maluma|KAROL G|Ozuna|Selena|Gloria Estefan|Celia Cruz|"
                    + "Marco Antonio Solís|Vicente Fernández|Los Tigres del Norte|"
                    + "Juan Luis Guerra|Aventura|Prince Royce|Camilo|Rauw Alejandro|"
                    + "Peso Pluma|Grupo Frontera|Christian Nodal|Carin León|Jesse & Joy|"
                    + "Alejandro Fernández|Pedro Infante|Buena Vista Social Club"},
            {ELECTRONIC, "Avicii|Kygo|Marshmello|The Chainsmokers|Zedd|Calvin Harris|"
                    + "David Guetta|Martin Garrix|Tiësto|deadmau5|Daft Punk|Skrillex|"
                    + "Alan Walker|ILLENIUM|ODESZA|Porter Robinson|Madeon|Flume|Disclosure|"
                    + "Swedish House Mafia|Alesso|Hardwell|Armin van Buuren|Above & Beyond|"
                    + "Seven Lions|Gryffin|Lost Frequencies|Robin Schulz|Sak Noel|Avicii|"
                    + "Kaskade|Eric Prydz|Fred again..|Rüfüs Du Sol|Lane 8|Chris Lake|"
                    + "Fisher|John Summit|Dom Dolla|Kx5|Galantis|Cash Cash|NERVO|"
                    + "Jonas Blue|Felix Jaehn|Major Lazer|DJ Snake|Diplo|Steve Aoki|"
                    + "Afrojack|Nicky Romero|W&W|Headhunterz|Noisestorm|Pegboard Nerds|"
                    + "Tobu|Elektronomia|Janji|Itro|Cartoon|NCS|Monstercat"},
    };

    /** Song titles that belong to a genre whoever sings them (hymns, old gospel songs). */
    private static final String[][] TITLES = {
            {HYMNS, "amazing grace|how great thou art|great is thy faithfulness|"
                    + "be thou my vision|come thou fount|come thou fount of every blessing|"
                    + "holy holy holy|rock of ages|nearer my god to thee|abide with me|"
                    + "a mighty fortress|a mighty fortress is our god|crown him with many crowns|"
                    + "and can it be|blessed assurance|the old rugged cross|in christ alone|"
                    + "when i survey the wondrous cross|when i survey|jesus paid it all|"
                    + "what a friend we have in jesus|softly and tenderly|just as i am|"
                    + "be still my soul|o the deep deep love of jesus|"
                    + "christ is mine forevermore|turn your eyes upon jesus|"
                    + "it is well with my soul|it is well|i surrender all|tis so sweet|"
                    + "tis so sweet to trust in jesus|there is a fountain|nothing but the blood|"
                    + "how firm a foundation|o worship the king|all hail the power|"
                    + "praise to the lord the almighty|before the throne of god above|"
                    + "his mercy is more|the power of the cross|o church arise|speak o lord|"
                    + "doxology|praise god from whom all blessings flow|"
                    + "o for a thousand tongues|joyful joyful we adore thee|"
                    + "my hope is built|the solid rock|leaning on the everlasting arms|"
                    + "i need thee every hour|savior like a shepherd lead us|"
                    + "guide me o thou great jehovah|o sacred head now wounded|"
                    + "my jesus i love thee|all creatures of our god and king|"
                    + "this is my fathers world|fairest lord jesus|good and gracious king|"
                    + "jesus thank you|man of sorrows what a name|living hope|"
                    + "come behold the wondrous mystery|o great god|all i have is christ|"
                    + "behold our god|by faith|the love of the father|yet not i but through christ in me|"
                    + "you are my hiding place|i will glory in my redeemer|"
                    + "jesus i my cross have taken|whiter than snow|near the cross|"
                    + "since jesus came into my heart|trust and obey|"
                    + "and can it be that i should gain|o love that will not let me go|"
                    + "come ye sinners poor and needy|jesus lover of my soul|"
                    + "the church s one foundation|the churchs one foundation|he leadeth me|"
                    + "power in the blood|there is power in the blood|take my life and let it be|"
                    + "how deep the fathers love for us|id rather have jesus|"
                    + "wonderful merciful savior|all hail the power of jesus name|"
                    + "rejoice the lord is king|come christians join to sing|i stand amazed|"
                    + "and can it be|it is finished|o perfect love|great is your faithfulness"},
            {GOSPEL, "ill fly away|i ll fly away|victory in jesus|in the garden|"
                    + "the lily of the valley|in the sweet bye and bye|in the sweet by and by|"
                    + "sweet bye and bye|shall we gather at the river|gather at the river|"
                    + "where the soul never dies|where soul never dies|i saw the light|"
                    + "farther along|precious memories|unclouded day|the unclouded day|"
                    + "ill meet you in the morning|when the roll is called up yonder|"
                    + "will the circle be unbroken|wayfaring stranger|down to the river to pray|"
                    + "angel band|i know who holds tomorrow|remind me dear lord|"
                    + "showers of blessing|showers of blessings|were you there|because he lives|"
                    + "he touched me|mansion over the hilltop|beulah land|peace in the valley|"
                    + "the old country church|lifes railway to heaven|ill have a new body|"
                    + "touch the hem of his garment|swing low sweet chariot|"
                    + "this little light of mine|oh happy day|go rest high on that mountain|"
                    + "i wouldnt take nothing for my journey now|camping in canaans land|"
                    + "i bowed on my knees and cried holy|sweet beulah land|"
                    + "when we all get to heaven|i ll meet you in the morning|"
                    + "keep on the sunny side|life s railway to heaven|i ll have a new body|"
                    + "this world is not my home|it is no secret|precious lord take my hand|"
                    + "take my hand precious lord|how beautiful heaven must be|"
                    + "if we never meet again|turn your radio on|i ll fly away o glory|"
                    + "softly and tenderly jesus is calling|leaning on the everlasting arms"},
    };

    /** Holiday songs: by title or a word in the title, whoever sings them. */
    private static final String[][] HOLIDAY_TITLES = {
            {CHRISTMAS, "christmas|xmas|o holy night|silent night|first noel|the first noel|"
                    + "noel noel|joyeux noel|o come all ye faithful|adeste fideles|"
                    + "angels we have heard on high|hark the herald|hark the herald angels sing|"
                    + "joy to the world|away in a manger|little drummer boy|what child is this|"
                    + "god rest ye merry gentlemen|god rest ye merry|go tell it on the mountain|"
                    + "o little town of bethlehem|it came upon the midnight clear|"
                    + "we three kings|deck the halls|let it snow|winter wonderland|"
                    + "white christmas|silver bells|feliz navidad|mary did you know|"
                    + "sleigh ride|carol of the bells|do you hear what i hear|"
                    + "have yourself a merry little|the christmas song|chestnuts roasting|"
                    + "holly jolly|rockin around the christmas tree|blue christmas|"
                    + "last christmas|jingle bell|jingle bells|jingle bell rock|"
                    + "twelve days of christmas|here comes santa claus|santa claus|santa baby|"
                    + "santa claus is coming to town|santa claus is comin to town|"
                    + "we wish you a merry christmas|good king wenceslas|o christmas tree|"
                    + "o tannenbaum|in the bleak midwinter|coventry carol|breath of heaven|"
                    + "gloria in excelsis|ding dong merrily|cantique de noel|"
                    + "o come o come emmanuel|o come o come immanuel|baby its cold outside|"
                    + "frosty the snowman|rudolph|rudolph the red nosed reindeer|nutcracker|"
                    + "the nutcracker|sugar plum fairy|dance of the sugar plum fairy|mistletoe|"
                    + "yuletide|nativity|away in a manger|once in royal davids city|"
                    + "angels from the realms of glory|i heard the bells on christmas day|"
                    + "it s beginning to look a lot like christmas|"
                    + "its beginning to look a lot like christmas|let there be peace on earth|"
                    + "the holly and the ivy|while shepherds watched|lo how a rose|"
                    + "silent night holy night|o holy night lyrics|light of the stable|"
                    + "christmas time is here|the most wonderful time of the year|"
                    + "its the most wonderful time of the year|happy xmas|run rudolph run|"
                    + "little saint nick|merry christmas everyone|wonderful christmastime|"
                    + "do they know its christmas|underneath the tree|mele kalikimaka|"
                    + "jingle bells rock|winter wonderland|let it snow let it snow|"
                    + "ill be home for christmas|i ll be home for christmas|grown up christmas list|"
                    + "the little drummer boy|o holy night christmas|the first nowell|"
                    + "hallelujah chorus|handels messiah|messiah hwv 56|emmanuel god with us|"
                    + "advent|advent hymn|a charlie brown christmas|linus and lucy|"
                    + "mary s boy child|marys boy child|star of wonder|born in bethlehem|"
                    + "sweet little jesus boy|go tell it|rise up shepherd and follow|"
                    + "o come let us adore him|glory to the newborn king|"
                    + "the snow lay on the ground|still still still|"
                    + "the virgin mary had a baby boy|children go where i send thee|"
                    + "do you hear what i hear|christmas canon|carol of the drum"},
            {EASTER, "easter|he is risen|christ the lord is risen today|christ the lord is risen|"
                    + "christ arose|up from the grave he arose|up from the grave|"
                    + "resurrection day|easter song|crown him lord of all on easter"},
            {THANKSGIVING, "thanksgiving|come ye thankful people|come ye thankful people come|"
                    + "we gather together|now thank we all our god|thanksgiving song"},
            {HALLOWEEN, "halloween|monster mash|this is halloween|spooky scary skeletons|"
                    + "ghostbusters|the addams family theme|thriller halloween|"
                    + "the time warp|time warp|somebody s watching me|"
                    + "somebodys watching me|purple people eater"},
            {NEW_YEAR, "auld lang syne|happy new year|new years day|new year s day|"
                    + "new years eve|new year s eve|what are you doing new years eve"},
            {PATRIOTIC, "star spangled banner|the star spangled banner|america the beautiful|"
                    + "god bless america|my country tis of thee|battle hymn of the republic|"
                    + "stars and stripes forever|the stars and stripes forever|"
                    + "god bless the usa|proud to be an american|youre a grand old flag|"
                    + "you re a grand old flag|yankee doodle|yankee doodle dandy|"
                    + "courtesy of the red white and blue|red white and blue|"
                    + "fourth of july|4th of july|independence day|god bless the u s a|"
                    + "this land is your land|national anthem|the marines hymn|"
                    + "anchors aweigh|the army goes rolling along|taps"},
    };

    /** Christmas songs that are sung in church: they sit next to hymns and worship in a mix. */
    private static final Map<String, String> SACRED_CAROLS = phrases(CHRISTMAS,
            "o holy night|silent night|first noel|the first noel|o come all ye faithful|"
                    + "adeste fideles|angels we have heard on high|hark the herald|"
                    + "joy to the world|away in a manger|what child is this|god rest ye merry|"
                    + "go tell it on the mountain|o little town of bethlehem|"
                    + "it came upon the midnight clear|we three kings|in the bleak midwinter|"
                    + "coventry carol|breath of heaven|gloria in excelsis|ding dong merrily|"
                    + "cantique de noel|o come o come emmanuel|o come o come immanuel|"
                    + "mary did you know|little drummer boy|the little drummer boy|nativity|"
                    + "once in royal davids city|angels from the realms of glory|"
                    + "i heard the bells on christmas day|the holly and the ivy|"
                    + "while shepherds watched|lo how a rose|light of the stable|"
                    + "do you hear what i hear|hallelujah chorus|handels messiah|"
                    + "emmanuel god with us|advent|born in bethlehem|sweet little jesus boy|"
                    + "o come let us adore him|glory to the newborn king|mary s boy child|"
                    + "marys boy child|star of wonder|rise up shepherd and follow|"
                    + "the snow lay on the ground|still still still|"
                    + "children go where i send thee|good king wenceslas");

    /** Words that say a genre wherever they appear (title, album, tags, channel, playlist). */
    private static final String[][] KEYWORDS = {
            {WORSHIP, "worship|praise and worship|worship songs|worship music|christian music|"
                    + "ccm|contemporary christian|praise songs|worship song|christian songs|"
                    + "christian worship"},
            {HYMNS, "hymn|hymns|hymnal|choir|choral|a cappella|acapella|hymn medley|"
                    + "hymns of faith|sacred harp|psalm|psalms|psalter|doxology"},
            {GOSPEL, "gospel|southern gospel|bluegrass gospel|country gospel|gospel music|"
                    + "gospel songs|gospel hymns|homecoming|gospel quartet"},
            {COUNTRY, "country|country music|honky tonk|outlaw country|classic country|"
                    + "country songs|texas country|red dirt"},
            {FOLK, "bluegrass|folk|folk music|banjo|fiddle|mandolin|americana|appalachian|"
                    + "old time|indie folk|folk song"},
            {OLDIES, "oldies|50s|60s|70s|80s|1950s|1960s|1970s|1980s|classic hits|motown|"
                    + "doo wop|disco|classic rock|golden oldies|oldies but goodies|"
                    + "yacht rock|soft rock"},
            {ROCK, "rock|hard rock|metal|heavy metal|punk|grunge|alternative|"
                    + "alternative rock|indie rock|metalcore|christian rock"},
            {POP, "pop|pop music|top hits|top 40|pop songs|indie pop|synthpop|dance pop"},
            {HIPHOP, "rap|hip hop|hiphop|trap|christian rap|christian hip hop|freestyle rap"},
            {RNB, "r and b|rnb|soul music|neo soul|motown soul|funk|quiet storm"},
            {JAZZ, "jazz|swing music|swing jazz|big band|bebop|blues|smooth jazz|bossa nova|crooner|"
                    + "jazz standards|delta blues"},
            {CLASSICAL, "symphony|concerto|sonata|nocturne|prelude|etude|fugue|requiem|"
                    + "opera|aria|orchestra|philharmonic|string quartet|classical|"
                    + "classical music|baroque|adagio|allegro|andante|largo|minuet|"
                    + "canon in d|clair de lune|moonlight sonata|fur elise|gregorian chant|"
                    + "cello suite|symphonie|overture|rhapsody|serenade|cantata|oratorio|"
                    + "mass in b minor|magnificat|gymnopedie|four seasons vivaldi|"
                    + "the four seasons|bolero|toccata|partita|scherzo|mazurka|polonaise|"
                    + "impromptu|lacrimosa|ave verum corpus|miserere"},
            {INSTRUMENTAL, "piano|instrumental|lofi|lo fi|study music|relaxing music|ambient|"
                    + "meditation music|sleep music|piano cover|piano version|"
                    + "relaxing piano|peaceful music|calm music|background music|"
                    + "guitar instrumental|instrumental hymns|piano hymns|chillhop|"
                    + "beats to relax|beats to study|soft piano|piano music|cello cover|"
                    + "violin cover|guitar cover|fingerstyle|acoustic instrumental"},
            {SOUNDTRACK, "soundtrack|ost|score|main theme|theme from|from the motion picture|"
                    + "film score|original motion picture soundtrack|movie theme|"
                    + "original soundtrack|epic music|epic orchestral|video game music|"
                    + "game soundtrack|end credits|opening theme|theme song|suite from|"
                    + "original score|from the original|musical|broadway|original cast"},
            {KIDS, "veggietales|veggie tales|silly songs|silly song|larryboy|kids songs|"
                    + "songs for kids|childrens songs|children s songs|nursery rhyme|"
                    + "nursery rhymes|lullaby|lullabies|kids worship|sunday school|"
                    + "toddler|preschool|bible songs for kids|vbs|kids music|kids praise"},
            {LATIN, "latin|reggaeton|salsa|bachata|cumbia|merengue|mariachi|corridos|"
                    + "banda|latin pop|musica latina"},
            {ELECTRONIC, "edm|electronic|house music|deep house|techno|trance|dubstep|"
                    + "drum and bass|synthwave|electro|future bass|progressive house|"
                    + "tropical house|dance music|club mix|eurodance"},
    };

    /** The server's genre names (in a song file's tags), and the genre each one means. */
    private static final String[][] SERVER_GENRES = {
            {CHRISTMAS, "christmas|holiday|christmas music|xmas|seasonal|holiday music|"
                    + "christmas carols|carols"},
            {WORSHIP, "worship|christian|contemporary christian|ccm|christian and gospel|"
                    + "praise and worship|christian pop|inspirational|religious|"
                    + "christian contemporary|praise"},
            {GOSPEL, "gospel|southern gospel|black gospel|bluegrass gospel|country gospel|"
                    + "traditional gospel"},
            {HYMNS, "hymn|hymns|sacred|choral|church music|chant|a cappella"},
            {COUNTRY, "country|contemporary country|traditional country|country and western|"
                    + "honky tonk|outlaw country|country pop|western"},
            {FOLK, "bluegrass|folk|singer songwriter|indie folk|folk rock|americana|"
                    + "acoustic|celtic|traditional folk|contemporary folk"},
            {OLDIES, "oldies|classic rock|50s|60s|70s|80s|doo wop|motown|disco|"
                    + "rock and roll|rock n roll|rockabilly|soft rock|yacht rock|new wave|"
                    + "classic pop"},
            {ROCK, "rock|alternative|alternative rock|hard rock|metal|heavy metal|punk|"
                    + "grunge|indie rock|indie|emo|post rock|christian rock|metalcore|"
                    + "progressive rock|pop rock|modern rock"},
            {POP, "pop|dance pop|indie pop|synthpop|k pop|kpop|adult contemporary|teen pop|"
                    + "electropop|pop punk|vocal|easy listening"},
            {HIPHOP, "hip hop|rap|hip hop rap|christian hip hop|christian rap|trap|"
                    + "gangsta rap|hiphop"},
            {RNB, "r and b|rnb|soul|r and b soul|neo soul|funk|contemporary r and b"},
            {JAZZ, "jazz|blues|swing|vocal jazz|big band|smooth jazz|bebop|jazz vocal|"
                    + "lounge|bossa nova"},
            {CLASSICAL, "classical|baroque|romantic|opera|orchestral|chamber music|"
                    + "classical period|modern classical|contemporary classical|"
                    + "renaissance|early music"},
            {INSTRUMENTAL, "instrumental|piano|new age|ambient|lofi|lo fi|chill|meditation|"
                    + "relaxation|chillout|downtempo|study"},
            {SOUNDTRACK, "soundtrack|film score|score|musicals|musical|broadway|video game|"
                    + "game|anime|stage and screen|film soundtrack|tv soundtrack|"
                    + "original score"},
            {KIDS, "children|childrens music|children s music|kids|family|childrens|"
                    + "lullabies|nursery"},
            {LATIN, "latin|reggaeton|salsa|latin pop|regional mexican|bachata|cumbia"},
            {ELECTRONIC, "electronic|edm|dance|house|techno|trance|electronica|dubstep|"
                    + "drum and bass|electro|idm|synthwave"},
    };

    /** In a title: a talk, a lesson, a show — not a song. */
    private static final Map<String, String> NOT_SONGS = phrases(NOT_MUSIC,
            "sermon|sermons|lecture|lectures|debate|debates|podcast|interview|episode|"
                    + "review|reaction|reacts|explained|documentary|tutorial|"
                    + "q and a|chapter|bible study|panel|discussion|unboxing|vlog|"
                    + "trailer|teaser|gameplay|walkthrough|lesson|webinar|preaching|devotional|"
                    + "apologetics|theology|doctrine|lecture series|"
                    + "full episode|audiobook|audio book|commentary|livestream|live stream|"
                    + "explainer|analysis|seminar|speech|testimony|"
                    + "no music|white noise|asmr|fireplace|rain sounds|ambience|yule log");

    /** YouTube's categories for what is not music. */
    private static final Set<String> TALK_CATEGORIES = Set.of("education", "news & politics",
            "news and politics", "science & technology", "science and technology",
            "howto & style", "howto and style", "gaming", "autos & vehicles",
            "autos and vehicles", "sports", "nonprofits & activism", "nonprofits and activism");

    /** In a title or the channel's name: it is a song. */
    private static final Pattern SONG_SIGNS = Pattern.compile("(?:^| )(?:official video|"
            + "official music video|official audio|official lyric video|lyric video|lyrics|"
            + "lyric|audio|music video|visualizer|official live video|live video|"
            + "official performance video|with lyrics|w lyrics|karaoke|acoustic version|"
            + "piano version|cover|remastered|remaster|single version|album version|"
            + "radio edit|feat|ft)(?: |$)");
    /** The same signs as a word list, to look up quickly. */
    private static final Map<String, String> SONG_SIGN_WORDS = phrases("song",
            "official video|official music video|official audio|official lyric video|"
                    + "lyric video|lyrics|lyric|audio|music video|visualizer|"
                    + "official live video|live video|official performance video|with lyrics|"
                    + "w lyrics|karaoke|acoustic version|piano version|cover|remastered|"
                    + "remaster|single version|album version|radio edit|feat|ft");

    private static boolean hasDigit(final String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isDigit(s.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    /** "Op. 9 No. 2", "BWV 1007", "No. 5 in C minor": classical. */
    private static final Pattern OPUS = Pattern.compile("(?:^| )(?:(?:op|opus|bwv|hwv|rv|kv)"
            + " \\d{1,4}|no \\d{1,3} in [a-g](?: |$))");
    /** Between an artist and a song in a title: "Artist - Song", "Song | Artist", "Song ~ A". */
    private static final Pattern SEPARATOR = Pattern.compile("\\s+[-–—|~•·/]\\s+|\\s+[-–—]|[-–—]\\s+");
    /** 'Artist "Song"'. */
    private static final Pattern QUOTED = Pattern.compile("^([^\"“”]+?)\\s+[\"“](.+?)[\"”].*$");
    /** "Song by Artist". */
    private static final Pattern BY = Pattern.compile("\\s+by\\s+", Pattern.CASE_INSENSITIVE);
    /** "(Official Video)", "[Lyrics]", "【MV】": parts of a title that aren't the song's name. */
    private static final Pattern BRACKETS = Pattern.compile("\\s*[(\\[【{][^)\\]】}]*[)\\]】}]");
    private static final Pattern JUNK_IN_BRACKETS = Pattern.compile("(?i)official|video|audio|"
            + "lyric|\\bhd\\b|\\bhq\\b|4k|1080p|remaster|visuali[sz]er|\\bmv\\b|m/v|explicit|"
            + "\\bclean\\b|full version|chord|with lyrics|w/ ?lyrics|best .* ever|"
            + "music video|performance|\\bsub\\b|subtitles|español|letra|karaoke|"
            + "\\bcc\\b|closed caption");
    private static final Pattern JUNK_TAIL = Pattern.compile("(?i)(?:\\s*[-–—|]?\\s*(?:"
            + "\\(?official (?:music |lyric |live )?(?:video|audio)\\)?|lyric video|"
            + "lyrics?|with lyrics|w/ ?lyrics|\\(?audio\\)?|hd|hq|4k|music video|"
            + "visuali[sz]er))+\\s*$");
    private static final Pattern QUOTES = Pattern.compile("^[\"“”'‘’]+|[\"“”'‘’]+$");
    private static final Pattern TOPIC = Pattern.compile("(?i)\\s*-\\s*topic\\s*$");
    private static final Pattern VEVO = Pattern.compile("(?i)vevo$|vevo\\b");
    private static final Pattern OFFICIAL_SUFFIX = Pattern.compile(
            "(?i)\\s*(?:official(?: channel| youtube channel| music)?|music)\\s*$");
    /** Between several artists: "A, B & C", "A x B", "A feat. B". */
    private static final Pattern ARTIST_SPLIT = Pattern.compile(
            "\\s*(?:,|&|\\band\\b|\\s+[x×]\\s+|\\bfeat\\.?|\\bft\\.?|\\bfeaturing\\b|"
                    + "\\bwith\\b|\\bw/)\\s*", Pattern.CASE_INSENSITIVE);
    /** A side of a title that is a version of the song, not who sings it ("Live", "2008 Remaster"). */
    private static final Pattern VERSION = Pattern.compile("(?i)^(?:\\d{4}\\s*)?(?:live|"
            + "remaster(?:ed)?|acoustic|instrumental|official|lyrics?|audio|video|cover|"
            + "remix|edit|version|single|demo|mono|stereo|radio edit|extended|unplugged|"
            + "reprise|t4g live|piano|karaoke)(?:\\b.*)?$");

    private static final Map<String, String> ARTIST_BY_NAME = new HashMap<>();
    private static final Map<String, String> ARTIST_DISPLAY = new HashMap<>();
    private static final Map<String, String> TITLE_GENRE = new HashMap<>();
    private static final Map<String, String> HOLIDAY_GENRE = new HashMap<>();
    private static final Map<String, String> KEYWORD_GENRE = new HashMap<>();
    private static final Map<String, String> SERVER_GENRE = new HashMap<>();
    private static final int LONGEST_PHRASE = 9;

    static {
        for (final String[] row : ARTISTS) {
            for (final String name : row[1].split("\\|")) {
                final String key = compact(name);
                if (!key.isEmpty() && !ARTIST_BY_NAME.containsKey(key)) {
                    ARTIST_BY_NAME.put(key, row[0]);
                    ARTIST_DISPLAY.put(key, name.trim());
                }
            }
        }
        for (final String[] row : TITLES) {
            TITLE_GENRE.putAll(phrases(row[0], row[1]));
        }
        for (final String[] row : HOLIDAY_TITLES) {
            HOLIDAY_GENRE.putAll(phrases(row[0], row[1]));
        }
        for (final String[] row : KEYWORDS) {
            KEYWORD_GENRE.putAll(phrases(row[0], row[1]));
        }
        for (final String[] row : SERVER_GENRES) {
            SERVER_GENRE.putAll(phrases(row[0], row[1]));
        }
    }

    private static Map<String, String> phrases(final String genre, final String list) {
        final Map<String, String> out = new HashMap<>();
        for (final String p : list.split("\\|")) {
            final String key = norm(p);
            if (!key.isEmpty()) {
                out.put(key, genre);
            }
        }
        return out;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Text
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * The text patterns, made once (making one per call made sorting 19,000 items take 38 s on
     * the phone). In a class of their own: the word lists above already use {@link #norm} while
     * this class is being set up.
     */
    private static final class Rx {
        static final Pattern MARKS = Pattern.compile("\\p{M}+");
        static final Pattern APOSTROPHES = Pattern.compile("['’‘`´]");
        static final Pattern NOT_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");
        /** norm()'s answers (the same channels and playlist names come again and again). */
        static final Map<String, String> NORMS = new java.util.concurrent.ConcurrentHashMap<>();
        static final int MOST_NORMS = 200_000;
        static final Map<Map<String, String>, Index> INDEXES =
                java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<>());
        /** knownArtist()'s answers ("" for none). */
        static final Map<String, String> ARTISTS = new java.util.concurrent.ConcurrentHashMap<>();
        /** cleanUploader()'s answers. */
        static final Map<String, String> CHANNELS = new java.util.concurrent.ConcurrentHashMap<>();
        /** firstArtist()'s answers. */
        static final Map<String, String> FIRST_ARTISTS =
                new java.util.concurrent.ConcurrentHashMap<>();
    }

    private static final Pattern SPACES = Pattern.compile("\\s+");
    private static final Pattern DOUBLE_QUOTES = Pattern.compile("[\"“”]");
    private static final Pattern BY_FIRST = Pattern.compile("(?i)^by\\s+");
    private static final Pattern TRAILING_MARKS = Pattern.compile("\\s*[-–—|~•:]+$");
    private static final Pattern AFTER_LAST_BRACKET =
            Pattern.compile("[)\\]]\\s+([^()\\[\\]]+)$");

    /** Lower case, no accents or apostrophes, words separated by single spaces. */
    static String norm(final String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        final String known = Rx.NORMS.get(s);
        if (known != null) {
            return known;
        }
        String t = s;
        for (int i = 0; i < t.length(); i++) {
            if (t.charAt(i) >= 128) {
                t = Normalizer.normalize(t, Normalizer.Form.NFD);
                break;
            }
        }
        final StringBuilder sb = new StringBuilder(t.length() + 8);
        boolean space = false;
        for (int i = 0; i < t.length(); i++) {
            final char ch = t.charAt(i);
            if (ch == '\'' || ch == '\u2019' || ch == '\u2018' || ch == '`' || ch == '\u00b4') {
                continue;                                  // "it's" → "its"
            }
            if (ch >= 128) {
                final int type = Character.getType(ch);
                if (type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK
                        || type == Character.COMBINING_SPACING_MARK) {
                    continue;                              // an accent
                }
            }
            if (ch == '&') {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append("and");
                space = true;
            } else if (Character.isLetterOrDigit(ch)) {
                if (space && sb.length() > 0) {
                    sb.append(' ');
                }
                space = false;
                sb.append(Character.toLowerCase(ch));
            } else {
                space = true;
            }
        }
        final String out = sb.toString();
        if (Rx.NORMS.size() > Rx.MOST_NORMS) {
            Rx.NORMS.clear();
        }
        Rx.NORMS.put(s, out);
        return out;
    }

    /** Letters and digits only: "MercyMe", "mercymeVEVO" without VEVO and "Mercy Me" match. */
    static String compact(final String s) {
        return norm(s).replace(" ", "");
    }

    /** A word list's first words and its longest phrase (in words), to look up quickly. */
    private static final class Index {
        final Set<String> first = new java.util.HashSet<>();
        int longest = 1;

        Index(final Map<String, String> dictionary) {
            for (final String phrase : dictionary.keySet()) {
                final String[] w = phrase.split(" ");
                first.add(w[0]);
                longest = Math.max(longest, w.length);
            }
        }
    }

    private static Index index(final Map<String, String> dictionary) {
        Index i = Rx.INDEXES.get(dictionary);
        if (i == null) {
            i = new Index(dictionary);
            Rx.INDEXES.put(dictionary, i);
        }
        return i;
    }

    /** The first phrase of {@code dictionary} found in {@code text}, as whole words, or null. */
    static String lookup(final Map<String, String> dictionary, final String text) {
        if (text.isEmpty()) {
            return null;
        }
        final Index index = index(dictionary);
        final String[] w = text.split(" ");
        for (int i = 0; i < w.length; i++) {
            if (!index.first.contains(w[i])) {
                continue;
            }
            final StringBuilder sb = new StringBuilder();
            for (int n = 0; n < index.longest && i + n < w.length; n++) {
                if (n > 0) {
                    sb.append(' ');
                }
                sb.append(w[i + n]);
                final String g = dictionary.get(sb.toString());
                if (g != null) {
                    return g;
                }
            }
        }
        return null;
    }

    /** Every genre a dictionary's phrases name in {@code text}, each counted once. */
    static List<String> lookupAll(final Map<String, String> dictionary, final String text) {
        final List<String> found = new ArrayList<>();
        if (text.isEmpty()) {
            return found;
        }
        final Index index = index(dictionary);
        final String[] w = text.split(" ");
        for (int i = 0; i < w.length; i++) {
            if (!index.first.contains(w[i])) {
                continue;
            }
            final StringBuilder sb = new StringBuilder();
            for (int n = 0; n < index.longest && i + n < w.length; n++) {
                if (n > 0) {
                    sb.append(' ');
                }
                sb.append(w[i + n]);
                final String g = dictionary.get(sb.toString());
                if (g != null && !found.contains(g)) {
                    found.add(g);
                }
            }
        }
        return found;
    }

    /** The channel without " - Topic", "VEVO", "Official". */
    static String cleanUploader(final String uploader) {
        final String known = Rx.CHANNELS.get(uploader);
        if (known != null) {
            return known;
        }
        String u = withoutTopic(uploader);
        final String lower = u.toLowerCase(Locale.ROOT);
        if (lower.contains("vevo")) {
            u = VEVO.matcher(u).replaceAll("");
        }
        if (lower.contains("official") || lower.trim().endsWith("music")) {
            u = OFFICIAL_SUFFIX.matcher(u).replaceAll("");
        }
        u = u.trim();
        Rx.CHANNELS.put(uploader, u);
        return u;
    }

    /** "Artist - Topic" → "Artist" (YouTube's channels made for an artist's songs). */
    static boolean isTopic(final String uploader) {
        final String u = uploader.trim();
        if (u.length() < 8 || !u.regionMatches(true, u.length() - 5, "topic", 0, 5)) {
            return false;
        }
        final String before = u.substring(0, u.length() - 5).trim();
        return before.endsWith("-");
    }

    static String withoutTopic(final String uploader) {
        if (!isTopic(uploader)) {
            return uploader;
        }
        final String u = uploader.trim();
        final String before = u.substring(0, u.length() - 5).trim();
        return before.substring(0, before.length() - 1).trim();
    }

    /** A known artist's genre for this name, or null. */
    static String artistGenre(final String name) {
        return ARTIST_BY_NAME.get(compact(name));
    }

    /** A known artist's genre for a channel ("Bethel Music", "mercymeVEVO"), or null. */
    static String channelGenre(final String uploader) {
        final String withMusic = withoutTopic(uploader);
        final String g = artistGenre(withMusic.toLowerCase(Locale.ROOT).contains("vevo")
                ? VEVO.matcher(withMusic).replaceAll("").trim() : withMusic.trim());
        return g != null ? g : artistGenre(cleanUploader(uploader));
    }

    /** A known artist named by this text (or by its first part, "A, B & C"), or null. */
    private static String knownArtist(final String text) {
        final String known = Rx.ARTISTS.get(text);
        if (known != null) {
            return known.isEmpty() ? null : known;
        }
        final String found = findArtist(text);
        if (Rx.ARTISTS.size() > Rx.MOST_NORMS) {
            Rx.ARTISTS.clear();
        }
        Rx.ARTISTS.put(text, found == null ? "" : found);
        return found;
    }

    private static String findArtist(final String text) {
        final String whole = compact(text);
        if (ARTIST_BY_NAME.containsKey(whole)) {
            return whole;
        }
        for (final String part : ARTIST_SPLIT.split(text)) {
            final String key = compact(part);
            if (key.length() > 1 && ARTIST_BY_NAME.containsKey(key)) {
                return key;
            }
        }
        return null;
    }

    /** The song's name without "(Official Video)", "Lyrics", quotes and the like. */
    static String cleanName(final String s) {
        String t = s;
        final Matcher m = BRACKETS.matcher(t);
        final StringBuilder sb = new StringBuilder();
        int last = 0;
        while (t.indexOf('(') >= 0 || t.indexOf('[') >= 0 || t.indexOf('【') >= 0
                || t.indexOf('{') >= 0 ? m.find() : false) {
            sb.append(t, last, m.start());
            if (!JUNK_IN_BRACKETS.matcher(m.group()).find()) {
                sb.append(m.group());
            }
            last = m.end();
        }
        sb.append(t.substring(last));
        t = sb.toString();
        final String lower = t.toLowerCase(Locale.ROOT);
        if (lower.contains("lyric") || lower.contains("official") || lower.contains("audio")
                || lower.contains("video") || lower.contains("visuali") || lower.endsWith("hd")
                || lower.endsWith("hq") || lower.endsWith("4k")) {
            t = JUNK_TAIL.matcher(t).replaceAll("");
        }
        t = trimQuotes(squeeze(t, true));
        return t.isEmpty() ? s.trim() : t;
    }

    /** One space between words; without double quotes when {@code noQuotes}. */
    static String squeeze(final String t, final boolean noQuotes) {
        final StringBuilder sb = new StringBuilder(t.length());
        boolean space = false;
        for (int i = 0; i < t.length(); i++) {
            final char ch = t.charAt(i);
            if (noQuotes && (ch == '"' || ch == '\u201c' || ch == '\u201d')) {
                continue;
            }
            if (Character.isWhitespace(ch)) {
                space = sb.length() > 0;
            } else {
                if (space) {
                    sb.append(' ');
                    space = false;
                }
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static boolean isQuote(final char ch) {
        return ch == '"' || ch == '\u201c' || ch == '\u201d' || ch == '\''
                || ch == '\u2018' || ch == '\u2019';
    }

    private static String trimQuotes(final String t) {
        int a = 0;
        int b = t.length();
        while (a < b && isQuote(t.charAt(a))) {
            a++;
        }
        while (b > a && isQuote(t.charAt(b - 1))) {
            b--;
        }
        return t.substring(a, b).trim();
    }

    private static boolean hasBracket(final String t) {
        return t.indexOf('(') >= 0 || t.indexOf('[') >= 0 || t.indexOf('\u3010') >= 0
                || t.indexOf('{') >= 0;
    }

    /** Brackets out ("(Official Video)", "[4K]"), one space between words. */
    static String withoutBrackets(final String t) {
        return squeeze(hasBracket(t) ? BRACKETS.matcher(t).replaceAll(" ") : t, false);
    }

    private static boolean hasSeparator(final String t) {
        for (int i = 0; i < t.length(); i++) {
            final char ch = t.charAt(i);
            if (ch == '-' || ch == '\u2013' || ch == '\u2014' || ch == '|' || ch == '~'
                    || ch == '\u2022' || ch == '\u00b7' || ch == '/') {
                return true;
            }
        }
        return false;
    }

    /**
     * Who sings it and the song's name, from the title and the channel: "Coldplay - Yellow
     * (Official Video)" → Coldplay, Yellow; "Oceans (Where Feet May Fail) - Hillsong UNITED" by
     * Hillsong UNITED → Hillsong UNITED, Oceans (Where Feet May Fail); "Who Am I - Casting
     * Crowns (w/ lyrics)" from a fan's channel → Casting Crowns, Who Am I.
     *
     * @return {artist, name, known artist key or ""}
     */
    static String[] artistAndName(final MusicSong s) {
        final String channel = cleanUploader(s.uploader);
        if (!s.albumArtist.isEmpty()) {
            final String key = knownArtist(s.albumArtist);
            return new String[]{s.albumArtist, cleanName(s.title), key == null ? "" : key};
        }
        final boolean topic = isTopic(s.uploader);
        final String bare = withoutBrackets(s.title);
        if (topic) {
            final String key = knownArtist(channel);
            return new String[]{display(key, channel), cleanName(s.title),
                    key == null ? "" : key};
        }
        final String channelKey = compact(channel);
        // 'Juice WRLD "Lucid Dreams"': an artist, then the song in quotes
        final Matcher quoted = QUOTED.matcher(bare);
        if ((bare.indexOf('"') >= 0 || bare.indexOf('“') >= 0) && quoted.matches()) {
            final String who = TRAILING_MARKS.matcher(quoted.group(1)).replaceAll("").trim();
            final String whoKey = knownArtist(who);
            if (whoKey != null || sameName(who, channelKey)) {
                return new String[]{display(whoKey, who), cleanName(quoted.group(2)),
                        whoKey == null ? orEmpty(knownArtist(channel)) : whoKey};
            }
        }
        final Matcher sep = SEPARATOR.matcher(bare);
        String[] sides = null;
        if (hasSeparator(bare) && sep.find()) {
            sides = new String[]{bare.substring(0, sep.start()).trim(),
                    bare.substring(sep.end()).trim()};
        } else if (bare.toLowerCase(Locale.ROOT).contains(" by ")) {
            final Matcher by = BY.matcher(bare);
            if (by.find() && knownArtist(bare.substring(by.end())) != null) {
                sides = new String[]{bare.substring(by.end()).trim(),
                        bare.substring(0, by.start()).trim()};
            }
        }
        if (sides != null) {
            final String left = sides[0];
            final String right = BY_FIRST.matcher(sides[1]).replaceFirst("");
            final boolean leftIsChannel = sameName(left, channelKey);
            final boolean rightIsChannel = sameName(right, channelKey);
            final String leftKey = knownArtist(left);
            final String rightKey = knownArtist(right);
            // the right side is a name only when all of it is one ("Song - Artist"), not when
            // it merely mentions one ("Song ft. Artist")
            final boolean rightIsArtist = ARTIST_BY_NAME.containsKey(compact(right));
            final String channelArtist = knownArtist(channel);
            if (leftIsChannel) {
                return new String[]{display(leftKey, left), nameFrom(s.title, left),
                        leftKey == null ? orEmpty(channelArtist) : leftKey};
            }
            if (rightIsChannel) {
                return new String[]{display(rightKey, right), nameFrom(s.title, right),
                        rightKey == null ? orEmpty(channelArtist) : rightKey};
            }
            if (leftKey != null && (!rightIsArtist || ARTIST_BY_NAME.containsKey(compact(left)))) {
                return new String[]{display(leftKey, left), nameFrom(s.title, left), leftKey};
            }
            if (rightKey != null) {
                return new String[]{display(rightKey, right), nameFrom(s.title, right),
                        rightKey};
            }
            if (channelArtist != null || VERSION.matcher(right).matches()) {
                return new String[]{display(channelArtist, channel), cleanName(left),
                        orEmpty(channelArtist)};
            }
            if (isKnownTitle(left) && !isKnownTitle(right)) {
                return new String[]{right, nameFrom(s.title, right), ""};
            }
            return new String[]{left, nameFrom(s.title, left), ""};
        }
        // "Come Thou Fount Of Every Blessing (lyrics & chord) Chris Rice": a known artist after
        // the brackets at the end (only then: "… Tip to the Police" is not by The Police)
        final Matcher lastBracket = AFTER_LAST_BRACKET.matcher(s.title);
        if ((s.title.indexOf(')') >= 0 || s.title.indexOf(']') >= 0) && lastBracket.find()) {
            final String tail = lastBracket.group(1).trim();
            final String tailKey = ARTIST_BY_NAME.containsKey(compact(tail)) ? compact(tail) : null;
            if (tailKey != null) {
                return new String[]{display(tailKey, tail),
                        cleanName(s.title.substring(0, lastBracket.start() + 1)), tailKey};
            }
        }
        final String key = knownArtist(channel);
        return new String[]{display(key, channel), cleanName(s.title), orEmpty(key)};
    }

    /** A hymn's, gospel song's or holiday song's title, as all of the text. */
    private static boolean isKnownTitle(final String text) {
        final String t = norm(text);
        return TITLE_GENRE.containsKey(t) || HOLIDAY_GENRE.containsKey(t);
    }

    private static String orEmpty(final String s) {
        return s == null ? "" : s;
    }

    private static boolean sameName(final String side, final String channelKey) {
        final String k = compact(side);
        if (k.length() < 3 || channelKey.length() < 3) {
            return false;
        }
        return k.equals(channelKey) || channelKey.startsWith(k) || k.startsWith(channelKey);
    }

    /**
     * How to write an artist: as the title or channel writes it, or the list's way when that
     * has no spaces ("mercymeVEVO" → MercyMe, "SovereignGraceMusic" → Sovereign Grace Music).
     */
    private static String display(final String key, final String text) {
        final String t = text.trim();
        if (key != null && t.indexOf(' ') < 0 && compact(t).equals(key)
                && ARTIST_DISPLAY.containsKey(key)) {
            return ARTIST_DISPLAY.get(key);
        }
        return t;
    }

    /** The song's name: the title without the artist's side. */
    private static String nameFrom(final String title, final String artistSide) {
        final Matcher sep = SEPARATOR.matcher(title);
        final List<String> parts = new ArrayList<>();
        int last = 0;
        while (sep.find()) {
            parts.add(title.substring(last, sep.start()));
            last = sep.end();
        }
        parts.add(title.substring(last));
        final String artist = compact(artistSide);
        final StringBuilder sb = new StringBuilder();
        for (final String p : parts) {
            final String bare = BY_FIRST.matcher(BRACKETS.matcher(p).replaceAll(" ").trim())
                    .replaceFirst("");
            if (compact(bare).equals(artist) || VERSION.matcher(bare).matches()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(" - ");
            }
            sb.append(p.trim());
        }
        if (sb.length() == 0) {
            return cleanName(title);
        }
        String name = sb.toString();
        final Matcher by = BY.matcher(name);
        if (by.find() && compact(name.substring(by.end())).equals(artist)) {
            name = name.substring(0, by.start());
        }
        return cleanName(name);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Sorting
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * A Home Media song you have played or put in a playlist is in the list twice: from the
     * server, with its artist, album and genres, and from here, where it is by "Artist · Album".
     * The second learns what the first knows, so that they are recognised as one song.
     */
    private static void shareWhatTheServerKnows(final List<MusicSong> songs) {
        final Map<String, MusicSong> fromServer = new HashMap<>();
        for (final MusicSong s : songs) {
            if (!s.albumArtist.isEmpty()) {
                fromServer.putIfAbsent(s.id(), s);
            }
        }
        if (fromServer.isEmpty()) {
            return;
        }
        for (final MusicSong s : songs) {
            final MusicSong known = s.albumArtist.isEmpty() ? fromServer.get(s.id()) : null;
            if (known != null) {
                s.albumArtist = known.albumArtist;
                s.album = known.album;
                s.serverGenres.addAll(known.serverGenres);
                s.audioOnly = known.audioOnly;
                s.year = known.year;
            }
        }
    }

    /**
     * Decides, for every song: whether it is music, its genre, a holiday song's other genre,
     * how sure that is, and who sings it under what name. Songs are judged together: an artist's
     * other songs and the playlists a song is in count too.
     */
    public static void classify(final List<MusicSong> songs) {
        shareWhatTheServerKnows(songs);
        final int n = songs.size();
        final int g = ALL.size();
        final double[][] ev = new double[n][g];
        final double[] music = new double[n];
        final double[] holiday = new double[n];
        final String[] artistKey = new String[n];

        // 1. each song by itself (on all cores: a phone's library is thousands of items)
        final int threads = n < 1000 ? 1
                : Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors()));
        final int chunk = (n + threads - 1) / threads;
        final List<Thread> workers = new ArrayList<>();
        final Throwable[] failed = new Throwable[1];
        for (int t = 0; t < threads; t++) {
            final int from = t * chunk;
            final int to = Math.min(n, from + chunk);
            final Runnable part = () -> {
                for (int i = from; i < to; i++) {
                    final MusicSong s = songs.get(i);
                    final String[] an = artistAndName(s);
                    s.artist = an[0];
                    s.name = an[1];
                    artistKey[i] = !an[2].isEmpty() ? an[2] : compact(firstArtist(an[0]));
                    music[i] = evidence(s, an[2], ev[i]);
                    holiday[i] = holidayEvidence(s, ev[i]);
                }
            };
            if (threads == 1) {
                part.run();
            } else {
                final Thread w = new Thread(() -> {
                    try {
                        part.run();
                    } catch (final Throwable e) {
                        synchronized (failed) {
                            failed[0] = e;
                        }
                    }
                }, "music-sort-" + t);
                workers.add(w);
                w.start();
            }
        }
        for (final Thread w : workers) {
            try {
                w.join();
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Sorting was interrupted", e);
            }
        }
        if (failed[0] != null) {
            throw new IllegalStateException("Sorting failed", failed[0]);
        }

        // 2. the playlists: how much of each is music
        final Map<String, List<Integer>> byPlaylist = new HashMap<>();
        for (int i = 0; i < n; i++) {
            for (final String p : songs.get(i).playlists) {
                byPlaylist.computeIfAbsent(p, k -> new ArrayList<>()).add(i);
            }
        }
        final Map<String, Double> musicShare = new HashMap<>();
        for (final Map.Entry<String, List<Integer>> e : byPlaylist.entrySet()) {
            int yes = 0;
            for (final int i : e.getValue()) {
                if (music[i] >= 2) {
                    yes++;
                }
            }
            musicShare.put(e.getKey(), yes / (double) e.getValue().size());
        }
        final boolean[] isMusic = new boolean[n];
        for (int i = 0; i < n; i++) {
            final MusicSong s = songs.get(i);
            double m = music[i];
            double context = 0;
            for (final String p : s.playlists) {
                final List<Integer> members = byPlaylist.get(p);
                final double share = musicShare.get(p);
                if (members.size() >= 4 && share >= .7) {
                    context = Math.max(context, 1.5);
                } else if (members.size() >= 4 && share <= .25) {
                    context = Math.min(context, -1);
                }
            }
            m += context;
            isMusic[i] = m >= 2;
            if (MusicGenres.NOT_MUSIC.equals(s.override)) {
                isMusic[i] = false;
            } else if (BY_KEY.containsKey(s.override)) {
                isMusic[i] = true;
            }
        }

        // 3. songs with little to go on take after the artist's other songs …
        final double[][] own = new double[n][];
        for (int i = 0; i < n; i++) {
            own[i] = ev[i].clone();
        }
        final Map<String, double[]> byArtist = new HashMap<>();
        final Map<String, Integer> artistCount = new HashMap<>();
        for (int i = 0; i < n; i++) {
            if (!isMusic[i] || artistKey[i].length() < 2 || top(own[i]) < 2.5) {
                continue;
            }
            final double[] d = byArtist.computeIfAbsent(artistKey[i], k -> new double[g]);
            final double[] share = withoutHolidays(normalized(own[i]));
            for (int k = 0; k < g; k++) {
                d[k] += share[k];
            }
            artistCount.merge(artistKey[i], 1, Integer::sum);
        }
        for (int i = 0; i < n; i++) {
            if (!isMusic[i] || top(own[i]) >= 2.5) {
                continue;
            }
            final double[] d = byArtist.get(artistKey[i]);
            if (d != null) {
                final int c = artistCount.get(artistKey[i]);
                for (int k = 0; k < g; k++) {
                    ev[i][k] += 2.0 * d[k] / c;
                }
            }
        }
        // … and after the playlists they are in, when a playlist is mostly one genre
        for (final List<Integer> members : byPlaylist.values()) {
            if (members.size() < 4) {
                continue;
            }
            final double[] votes = new double[g];
            int sure = 0;
            for (final int i : members) {
                if (isMusic[i] && top(own[i]) >= 2.5) {
                    votes[argmax(own[i])]++;
                    sure++;
                }
            }
            if (sure < 3) {
                continue;
            }
            final int best = argmax(votes);
            final double share = votes[best] / sure;
            if (share < .6) {
                continue;
            }
            for (final int i : members) {
                if (isMusic[i] && top(own[i]) < 2.5) {
                    ev[i][best] += 1.5 * share;
                }
            }
        }

        // 4. the decision
        final int otherIndex = INDEX.get(OTHER);
        for (int i = 0; i < n; i++) {
            final MusicSong s = songs.get(i);
            s.music = isMusic[i];
            s.genre = "";
            s.base = "";
            s.confidence = 0;
            if (!isMusic[i]) {
                continue;
            }
            if (BY_KEY.containsKey(s.override)) {
                s.genre = s.override;
                s.confidence = 1;
                if (BY_KEY.get(s.override).holiday) {
                    s.base = bestOf(withoutHolidays(ev[i]), otherIndex);
                }
                continue;
            }
            final double[] e = ev[i];
            final int best = argmax(e);
            final double total = sum(e);
            if (e[best] < 1.5) {
                s.genre = OTHER;
                s.confidence = 0;
            } else {
                s.genre = ALL.get(best).key;
                s.confidence = e[best] / total;
            }
            // a holiday title wins over who sings it; its other genre places it in a mix
            if (holiday[i] >= 5 || ALL.get(best).holiday) {
                final int h = argmaxHoliday(e);
                if (h >= 0) {
                    s.genre = ALL.get(h).key;
                    s.base = bestOf(withoutHolidays(e), otherIndex);
                    s.confidence = Math.max(s.confidence, .9);
                }
            }
        }
        forgetText();
    }

    /** The text caches only help while sorting; they would hold thousands of titles. */
    private static void forgetText() {
        Rx.NORMS.clear();
        Rx.ARTISTS.clear();
        Rx.CHANNELS.clear();
        Rx.FIRST_ARTISTS.clear();
    }

    private static String bestOf(final double[] e, final int otherIndex) {
        final int b = argmax(e);
        return e[b] >= 1.5 ? ALL.get(b).key : ALL.get(otherIndex).key;
    }

    /** The first of several artists ("Vince Gill, Alison Krauss" → Vince Gill). */
    static String firstArtist(final String artist) {
        final String known = Rx.FIRST_ARTISTS.get(artist);
        if (known != null) {
            return known;
        }
        final String[] parts = ARTIST_SPLIT.split(artist);
        final String first = parts.length == 0 ? artist : parts[0];
        if (Rx.FIRST_ARTISTS.size() > Rx.MOST_NORMS) {
            Rx.FIRST_ARTISTS.clear();
        }
        Rx.FIRST_ARTISTS.put(artist, first);
        return first;
    }

    /**
     * Adds a song's own genre evidence to {@code ev} and returns how much it looks like music
     * (2 or more: music).
     */
    private static double evidence(final MusicSong s, final String known, final double[] ev) {
        final String title = norm(s.title);
        final String channel = norm(s.uploader);
        final String album = norm(s.album);
        double m = 0;

        // who sings it
        if (!known.isEmpty()) {
            add(ev, ARTIST_BY_NAME.get(known), 3);
            m += 2;
        } else {
            final String byChannel = channelGenre(s.uploader);
            if (byChannel != null) {
                add(ev, byChannel, 2.5);
                m += 2;
            }
        }
        // the server's genres
        boolean first = true;
        for (final String sg : s.serverGenres) {
            final String gk = lookup(SERVER_GENRE, norm(sg));
            if (gk != null) {
                add(ev, gk, first ? 3 : 2);
                first = false;
            }
        }
        if (!s.serverGenres.isEmpty()) {
            m += 2;
        }
        // titles that belong to a genre whoever sings them
        final String name = norm(s.name.isEmpty() ? s.title : s.name);
        final String titleGenre = TITLE_GENRE.get(name) != null ? TITLE_GENRE.get(name)
                : lookup(TITLE_GENRE, title);
        if (titleGenre != null) {
            final boolean exact = TITLE_GENRE.get(name) != null;
            add(ev, titleGenre, exact ? 2.5 : 2);
            m += 1;
            // a hymn by Johnny Cash or Alan Jackson, Elvis's gospel: country gospel
            final String singer = known.isEmpty() ? channelGenre(s.uploader)
                    : ARTIST_BY_NAME.get(known);
            if (exact && (COUNTRY.equals(singer) || FOLK.equals(singer)
                    || OLDIES.equals(singer))) {
                add(ev, GOSPEL, 3.5);
            }
        }
        // genre words
        for (final String gk : lookupAll(KEYWORD_GENRE, title)) {
            add(ev, gk, 2);
            m += .5;
        }
        for (final String gk : lookupAll(KEYWORD_GENRE, album)) {
            add(ev, gk, 2);
        }
        for (final String gk : lookupAll(KEYWORD_GENRE, channel)) {
            add(ev, gk, 1.5);
        }
        if (hasDigit(title) && OPUS.matcher(title).find()) {
            add(ev, CLASSICAL, 2.5);
            m += 1;
        }
        int tagged = 0;
        for (final String tag : s.tags) {
            for (final String gk : lookupAll(KEYWORD_GENRE, norm(tag))) {
                if (tagged < 6) {
                    add(ev, gk, 1);
                    tagged++;
                }
            }
        }
        // your playlists' names
        for (final String p : s.playlists) {
            final String pn = norm(p);
            final String byArtist = artistGenre(p);
            if (byArtist != null) {
                add(ev, byArtist, 2);
            }
            for (final String gk : lookupAll(KEYWORD_GENRE, pn)) {
                add(ev, gk, 2.5);
            }
        }

        // is it music at all?
        if (s.audioOnly && s.serviceId != ARCHIVE) {
            m += 2.5;
        }
        if (MUSIC_SERVICES.contains(s.serviceId)) {
            m += 2;
        }
        if (isTopic(s.uploader) || s.uploader.toLowerCase(Locale.ROOT).contains("vevo")) {
            m += 2.5;
        }
        if (lookup(SONG_SIGN_WORDS, title) != null) {
            m += 1.5;
        }
        final String category = s.category.toLowerCase(Locale.ROOT);
        if (category.equals("music")) {
            m += 3;
        } else if (TALK_CATEGORIES.contains(category)) {
            m -= 3;
        }
        final long d = s.duration;
        final boolean longForm = title.contains("full album") || title.contains("playlist")
                || ev[INDEX.get(CLASSICAL)] >= 2;
        if (d > 0) {
            if (d < 45) {
                m -= 1.5;
            } else if (d >= 90 && d <= 480) {
                m += 1;
            } else if (d > 720 && d <= 1200) {
                m -= longForm ? 0 : 1.5;
            } else if (d > 1200) {
                m -= longForm ? .5 : 3.5;
            }
        }
        m -= Math.min(6, 3 * lookupAll(NOT_SONGS, title).size());
        return m;
    }

    /** Adds holiday evidence to {@code ev}; returns the strongest found (5 or more: certain). */
    private static double holidayEvidence(final MusicSong s, final double[] ev) {
        double best = 0;
        final String name = norm(s.name.isEmpty() ? s.title : s.name);
        final String h = HOLIDAY_GENRE.get(name) != null ? HOLIDAY_GENRE.get(name)
                : lookup(HOLIDAY_GENRE, name);
        if (h != null) {
            add(ev, h, 6);
            best = 6;
        } else {
            final String inTitle = lookup(HOLIDAY_GENRE, norm(s.title));
            if (inTitle != null) {
                add(ev, inTitle, 4);
                best = 4;
            }
        }
        final String inAlbum = lookup(HOLIDAY_GENRE, norm(s.album));
        if (inAlbum != null) {
            add(ev, inAlbum, 4);
            best = Math.max(best, 4);
        }
        for (final String sg : s.serverGenres) {
            if (CHRISTMAS.equals(lookup(SERVER_GENRE, norm(sg)))) {
                add(ev, CHRISTMAS, 2);
                best = Math.max(best, 5);
            }
        }
        for (final String p : s.playlists) {
            final String inPlaylist = lookup(HOLIDAY_GENRE, norm(p));
            if (inPlaylist != null) {
                add(ev, inPlaylist, 4);
                best = Math.max(best, 4);
            }
        }
        for (final String tag : s.tags) {
            final String inTag = lookup(HOLIDAY_GENRE, norm(tag));
            if (inTag != null) {
                add(ev, inTag, 1);
            }
        }
        return best;
    }

    private static void add(final double[] ev, final String genre, final double weight) {
        final Integer i = INDEX.get(genre);
        if (i != null) {
            ev[i] += weight;
        }
    }

    private static int argmax(final double[] a) {
        int best = 0;
        for (int i = 1; i < a.length; i++) {
            if (a[i] > a[best]) {
                best = i;
            }
        }
        return best;
    }

    private static int argmaxHoliday(final double[] a) {
        int best = -1;
        for (int i = 0; i < a.length; i++) {
            if (ALL.get(i).holiday && a[i] > 0 && (best < 0 || a[i] > a[best])) {
                best = i;
            }
        }
        return best;
    }

    private static double top(final double[] a) {
        return a[argmax(a)];
    }

    private static double sum(final double[] a) {
        double s = 0;
        for (final double v : a) {
            s += v;
        }
        return s;
    }

    private static double[] normalized(final double[] a) {
        final double s = sum(a);
        final double[] out = new double[a.length];
        if (s > 0) {
            for (int i = 0; i < a.length; i++) {
                out[i] = a[i] / s;
            }
        }
        return out;
    }

    private static double[] withoutHolidays(final double[] a) {
        final double[] out = a.clone();
        for (int i = 0; i < out.length; i++) {
            if (ALL.get(i).holiday) {
                out[i] = 0;
            }
        }
        return out;
    }

    /**
     * The same song uploaded several times (the artist's "- Topic" upload, the official video,
     * a lyrics channel's copy) as one: the version you play most, or that is in your playlists,
     * stands for all of them, with their plays added up and the latest play. Call once, after
     * {@link #classify}; what isn't music stays as it is.
     */
    public static List<MusicSong> distinct(final List<MusicSong> songs) {
        final Map<String, MusicSong> best = new LinkedHashMap<>();
        final Map<String, List<MusicSong>> versions = new HashMap<>();
        final List<MusicSong> out = new ArrayList<>(songs.size());
        for (final MusicSong s : songs) {
            if (!s.music) {
                out.add(s);
                continue;
            }
            final String key = songKey(s);
            if (key.length() < 3) {
                out.add(s);
                continue;
            }
            versions.computeIfAbsent(key, k -> new ArrayList<>()).add(s);
            final MusicSong current = best.get(key);
            if (current == null || versionScore(s) > versionScore(current)) {
                best.put(key, s);
            }
        }
        for (final Map.Entry<String, MusicSong> e : best.entrySet()) {
            final MusicSong keep = e.getValue();
            final List<MusicSong> all = versions.get(e.getKey());
            if (all.size() > 1) {
                // (the same address twice is the same plays, counted here and by the server)
                final Map<String, Integer> plays = new HashMap<>();
                long last = 0;
                for (final MusicSong v : all) {
                    plays.merge(v.id(), Math.max(0, v.plays), Math::max);
                    last = Math.max(last, v.lastPlayed);
                    for (final String p : v.playlists) {
                        if (!keep.playlists.contains(p)) {
                            keep.playlists.add(p);
                        }
                    }
                }
                keep.plays = plays.values().stream().mapToInt(Integer::intValue).sum();
                keep.lastPlayed = last;
            }
            out.add(keep);
        }
        forgetText();
        return out;
    }

    /** Who sings it and what it is called, without brackets: the same for every upload. */
    static String songKey(final MusicSong s) {
        final String name = compact(withoutBrackets(s.name));
        final String artist = compact(firstArtist(s.artist));
        return name.isEmpty() ? "" : artist + "|" + name;
    }

    private static double versionScore(final MusicSong s) {
        return 3.0 * s.plays + 5.0 * s.playlists.size()
                + (isTopic(s.uploader) ? 2 : 0)
                + (s.title.toLowerCase(Locale.ROOT).contains("official") ? 1 : 0)
                + (s.serviceId == 5 ? 4 : 0);
    }

    /** How many songs each genre has, in {@link #ALL}'s order, without empty ones. */
    public static Map<String, Integer> counts(final List<MusicSong> songs) {
        final Map<String, Integer> counts = new LinkedHashMap<>();
        for (final Genre genre : ALL) {
            int c = 0;
            for (final MusicSong s : songs) {
                if (s.music && genre.key.equals(s.genre)) {
                    c++;
                }
            }
            if (c > 0) {
                counts.put(genre.key, c);
            }
        }
        return counts;
    }
}
