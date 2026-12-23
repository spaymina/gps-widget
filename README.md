An online/offline widget that displays the current location, altitude, direction of travel (N, S, E, W), number of satellites, and positioning accuracy.

When online, it saves streets and cities that have been travelled through to a database, allowing them to be displayed later even when offline.

The widget also supports importing extracted data, for example from extract.bbbike.org.

Recording points every 40 metres across an area of 2,000 km² results in a .txt file of approximately 10 MB.

A script for extracting data from a selected map area downloaded from bbbike.org

```python
import osmium
import math

PBF_FILE = "planet_14.000_50.000.osm.pbf"
OUTPUT_FILE = "import.txt"
STEP_METERS = 40.0  # Každých 40 metrov uloží jeden bod

def haversine(lat1, lon1, lat2, lon2):
    R = 6371000.0
    phi1, phi2 = math.radians(lat1), math.radians(lat2)
    dphi = math.radians(lat2 - lat1)
    dlambda = math.radians(lon2 - lon1)
    a = math.sin(dphi/2)**2 + math.cos(phi1)*math.cos(phi2)*math.sin(dlambda/2)**2
    return 2 * R * math.atan2(math.sqrt(a), math.sqrt(1 - a))

class DenseAreaExtractor(osmium.SimpleHandler):
    def __init__(self):
        super().__init__()
        self.cities = []
        self.points = []

    def node(self, n):
        if not n.location.valid():
            return
        place = n.tags.get('place')
        name = n.tags.get('name')
        if place in ('city', 'town', 'village', 'suburb', 'hamlet') and name:
            self.cities.append((n.location.lat, n.location.lon, name))

    def way(self, w):
        if 'highway' in w.tags and 'name' in w.tags:
            name = w.tags.get('name')
            coords = [(n.lat, n.lon) for n in w.nodes if n.location.valid()]
            if not coords:
                return
            
            # Vždy uložíme prvý bod ulice
            self.points.append((coords[0][0], coords[0][1], name))
            
            # Prechádzame jednotlivé úseky ulice a dopĺňame body každých 40 metrov
            for i in range(len(coords) - 1):
                lat1, lon1 = coords[i]
                lat2, lon2 = coords[i + 1]
                dist = haversine(lat1, lon1, lat2, lon2)
                if dist > STEP_METERS:
                    steps = int(dist // STEP_METERS)
                    for s in range(1, steps + 1):
                        frac = (s * STEP_METERS) / dist
                        ilat = lat1 + (lat2 - lat1) * frac
                        ilon = lon1 + (lon2 - lon1) * frac
                        self.points.append((ilat, ilon, name))
                # Uložíme aj koniec úseku (križovatku/zákrutu)
                self.points.append((lat2, lon2, name))

print("Čítam súbor výrezu a generujem hustú sieť bodov...")
handler = DenseAreaExtractor()
handler.apply_file(PBF_FILE, locations=True)

print(f"Vygenerovaných {len(handler.points)} bodov. Priraďujem obce...")

def find_nearest_city(lat, lon, cities):
    best_name = ""
    best_dist = 999999.0
    cos_lat = math.cos(math.radians(lat))
    for clat, clon, cname in cities:
        d = (lat - clat)**2 + ((lon - clon) * cos_lat)**2
        if d < best_dist:
            best_dist = d
            best_name = cname
    return best_name

with open(OUTPUT_FILE, "w", encoding="utf-8") as f:
    f.write("# Husté pokrytie po 40m (Formát: sirka;dlzka;Ulica|Obec)\n")
    for lat, lon, street in handler.points:
        city = find_nearest_city(lat, lon, handler.cities)
        if city:
            f.write(f"{lat:.6f};{lon:.6f};{street}|{city}\n")
        else:
            f.write(f"{lat:.6f};{lon:.6f};{street}\n")

print(f"Hotovo! Súbor {OUTPUT_FILE} má {len(handler.points)} riadkov.")

```
