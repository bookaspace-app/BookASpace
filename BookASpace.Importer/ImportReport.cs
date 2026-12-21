using System.Text;

namespace BookASpace.Importer;

public enum Outcome
{
    Created,
    Updated,
    Skipped,
    Failed,
}

/// <summary>What the run did: counts for each table, the failures, and the judgment calls it made, which are notes.</summary>
public sealed class ImportReport
{
    private const int MaxExamples = 3;

    public sealed class Counts
    {
        public int Fetched, Created, Updated, Skipped, Failed;
    }

    private readonly Dictionary<string, Counts> _counts = [];
    private readonly Dictionary<string, (int Count, List<string> Examples)> _notes = [];
    private readonly List<(string Table, string Key, string Reason)> _failures = [];

    public int Failed => _counts.Values.Sum(c => c.Failed);

    public Counts this[string table] => _counts.TryGetValue(table, out var counts) ? counts : _counts[table] = new Counts();

    public void Fetched(string table, int count) => this[table].Fetched += count;

    public void Record(string table, Outcome outcome)
    {
        var counts = this[table];
        switch (outcome)
        {
            case Outcome.Created: counts.Created++; break;
            case Outcome.Updated: counts.Updated++; break;
            case Outcome.Skipped: counts.Skipped++; break;
            case Outcome.Failed: counts.Failed++; break;
        }
    }

    public void Fail(string table, string key, string reason)
    {
        Record(table, Outcome.Failed);
        _failures.Add((table, key, reason));
    }

    /// <summary>A judgment call that was applied to the row with this key. The same text is counted, with a few keys as examples.</summary>
    public void Note(string text, string key)
    {
        var (count, examples) = _notes.GetValueOrDefault(text, (0, []));
        if (examples.Count < MaxExamples)
        {
            examples.Add(key);
        }

        _notes[text] = (count + 1, examples);
    }

    /// <summary>A fact about the run that is not about one row.</summary>
    public void Info(string text) => _notes.TryAdd(text, (0, []));

    public string Render(string title)
    {
        var text = new StringBuilder().AppendLine(title);
        var width = Math.Max(24, (_counts.Keys.Select(k => k.Length).DefaultIfEmpty(0).Max()) + 2);
        text.AppendLine("Table".PadRight(width) + string.Concat(new[] { "fetched", "created", "updated", "skipped", "failed" }.Select(h => h.PadLeft(9))));
        foreach (var (table, c) in _counts)
        {
            text.AppendLine(table.PadRight(width) + string.Concat(new[] { c.Fetched, c.Created, c.Updated, c.Skipped, c.Failed }.Select(n => n.ToString().PadLeft(9))));
        }

        if (_notes.Count > 0)
        {
            text.AppendLine().AppendLine("Notes:");
            foreach (var (note, (count, examples)) in _notes)
            {
                text.AppendLine($"  - {note}" + (count > 0 ? $": {count} (for example {string.Join(", ", examples)})" : ""));
            }
        }

        if (_failures.Count > 0)
        {
            text.AppendLine().AppendLine("Failed rows:");
            foreach (var (table, key, reason) in _failures)
            {
                text.AppendLine($"  - {table} {key}: {reason}");
            }
        }

        return text.ToString();
    }
}
