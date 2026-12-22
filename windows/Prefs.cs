using System;
using System.Collections.Generic;
using System.IO;
using System.Web.Script.Serialization;

namespace NewPipeDesktop
{
    /// <summary>What the window itself remembers (size, zoom, updates), in window.json next to the library.</summary>
    internal sealed class Prefs
    {
        private readonly string file = Path.Combine(Program.DataDir, "window.json");
        private readonly Dictionary<string, object> values;

        internal Prefs()
        {
            try
            {
                values = Json.Object(File.ReadAllText(file));
            }
            catch (Exception e) when (e is IOException || e is UnauthorizedAccessException || e is ArgumentException)
            {
                values = null;   // the first start, or a damaged file: begin again
            }
            values = values ?? new Dictionary<string, object>();
        }

        internal T Get<T>(string key, T otherwise)
        {
            if (!values.TryGetValue(key, out var v) || v == null) return otherwise;
            try { return (T)Convert.ChangeType(v, typeof(T), System.Globalization.CultureInfo.InvariantCulture); }
            catch (Exception e) when (e is InvalidCastException || e is FormatException || e is OverflowException) { return otherwise; }
        }

        internal void Set(string key, object value)
        {
            values[key] = value;
        }

        internal void Save()
        {
            try { File.WriteAllText(file, Json.Text(values)); }
            catch (Exception e) when (e is IOException || e is UnauthorizedAccessException) { /* not worth a message */ }
        }
    }

    internal static class Json
    {
        internal static string Text(object o)
        {
            return new JavaScriptSerializer { MaxJsonLength = int.MaxValue }.Serialize(o);
        }

        /// <summary>A JSON object, or null if the text holds something else.</summary>
        internal static Dictionary<string, object> Object(string text)
        {
            return new JavaScriptSerializer { MaxJsonLength = int.MaxValue }.DeserializeObject(text) as Dictionary<string, object>;
        }
    }
}
