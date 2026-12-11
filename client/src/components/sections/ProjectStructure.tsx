import Section from './Section';
import { ProjectStructure as ProjectStructureType } from '../../types/api';

interface ProjectStructureProps {
  structure: ProjectStructureType;
}

export default function ProjectStructure({ structure }: ProjectStructureProps) {
  return (
    <Section title="Project Structure">
      <div className="space-y-4">
        <div>
          <span className="text-[#a3a3a3] text-sm">Directories:</span>
          <ul className="mt-2 space-y-1">
            {structure.directories?.map((dir, index) => (
              <li key={index} className="text-[#e5e5e5] font-mono text-sm">
                {dir}
              </li>
            ))}
          </ul>
        </div>
        <div>
          <span className="text-[#a3a3a3] text-sm">Indexed Files:</span>
          <p className="text-[#e5e5e5] font-mono">{structure.fileCount}</p>
        </div>
      </div>
    </Section>
  );
}
