import Section from './Section';
import { EntryPoint } from '../../types/api';

interface EntryPointsProps {
  entryPoints: EntryPoint[];
}

export default function EntryPoints({ entryPoints }: EntryPointsProps) {
  return (
    <Section title="Entry Points">
      <div className="space-y-6">
        {entryPoints.map((entry, index) => (
          <div key={index} className="space-y-2">
            <div>
              <span className="text-[#bdadb2] text-sm">File:</span>
              <p className="text-[#f5eef0] font-mono text-sm">{entry.filePath}</p>
            </div>
            <div>
              <span className="text-[#bdadb2] text-sm">Class:</span>
              <p className="text-[#f5eef0] font-mono text-sm">
                {entry.className}
              </p>
            </div>
            <div>
              <span className="text-[#bdadb2] text-sm">Method:</span>
              <p className="text-[#f5eef0] font-mono text-sm">{entry.methodName}</p>
            </div>
            {index < entryPoints.length - 1 && (
              <div className="border-t border-[#41292c] mt-4" />
            )}
          </div>
        ))}
      </div>
    </Section>
  );
}
