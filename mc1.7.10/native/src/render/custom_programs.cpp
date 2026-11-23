#include "render/custom_programs.h"

#include "core/error.h"
#include "core/log.h"
#include "render/vertex_layout.h"
#include "shaderpack/compiler.h"
#include "vulkan/device.h"

namespace at {
    CustomPrograms::CustomPrograms(const Device &device)
        : device(device), compiler(std::make_unique<shaderpack::ShaderCompiler>(device.apiVersion)) {
    }

    CustomPrograms::~CustomPrograms() {
        for (Program &program: programs) {
            if (program.fragmentModule) vkDestroyShaderModule(device.handle, program.fragmentModule, nullptr);
            for (VkShaderModule module: program.vertexModules) {
                if (module) vkDestroyShaderModule(device.handle, module, nullptr);
            }
        }
    }

    // The vertex inputs a layout provides, as the defines the translated vertex stage tests, placed after #version.
    static std::string withInputs(const std::string &source, u32 mask) {
        std::string defines;
        if (mask & VertexLayout::COLOR) defines += "#define HAS_COLOR\n";
        if (mask & VertexLayout::TEXTURE0) defines += "#define HAS_UV0\n";
        if (mask & VertexLayout::TEXTURE1) defines += "#define HAS_UV1\n";
        if (mask & VertexLayout::NORMAL) defines += "#define HAS_NORMAL\n";
        std::size_t line = source.find('\n');
        if (line == std::string::npos) return source + "\n" + defines;
        return source.substr(0, line + 1) + defines + source.substr(line + 1);
    }

    VkShaderModule CustomPrograms::build(bool vertexStage, const std::string &source, u32 mask, std::string &log) {
        std::string text = vertexStage ? withInputs(source, mask) : source;
        shaderpack::CompiledShader compiled = compiler->compile(
            vertexStage ? shaderpack::ShaderStage::VERTEX : shaderpack::ShaderStage::FRAGMENT,
            vertexStage ? "mod program (vertex)" : "mod program (fragment)", text);
        if (!compiled.ok()) {
            log = compiled.log.empty() ? "the shader did not compile" : compiled.log;
            return VK_NULL_HANDLE;
        }
        VkShaderModuleCreateInfo info{.sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
        info.codeSize = compiled.code.size() * 4;
        info.pCode = compiled.code.data();
        VkShaderModule module = VK_NULL_HANDLE;
        check(vkCreateShaderModule(device.handle, &info, nullptr, &module), "vkCreateShaderModule");
        return module;
    }

    u32 CustomPrograms::create(const std::string &vertex, const std::string &fragment, std::string &log) {
        std::lock_guard guard(lock);
        for (std::size_t i = 0; i < programs.size(); i++) {
            if (programs[i].vertex == vertex && programs[i].fragment == fragment) return static_cast<u32>(i + 1);
        }
        if (programs.size() >= MAX) {
            log = "this renderer holds at most 31 different GLSL programs";
            return 0;
        }
        Program program;
        program.vertex = vertex;
        program.fragment = fragment;
        program.fragmentModule = build(false, fragment, 0, log);
        if (!program.fragmentModule) return 0;
        // Compiled now for the immediate-mode format (position, texture, colour, normal), so a mistake in the
        // vertex stage is reported at link time like the driver would; other formats compile when first drawn.
        constexpr u32 IMMEDIATE = VertexLayout::COLOR | VertexLayout::TEXTURE0 | VertexLayout::NORMAL;
        program.vertexModules[IMMEDIATE] = build(true, vertex, IMMEDIATE, log);
        if (!program.vertexModules[IMMEDIATE]) {
            vkDestroyShaderModule(device.handle, program.fragmentModule, nullptr);
            return 0;
        }
        programs.push_back(std::move(program));
        log::info("Compiled GLSL program %zu for a mod", programs.size());
        return static_cast<u32>(programs.size());
    }

    VkShaderModule CustomPrograms::vertex(u32 id, u32 mask) {
        std::lock_guard guard(lock);
        if (id == 0 || id > programs.size()) fail("Unknown GLSL program " + std::to_string(id));
        Program &program = programs[id - 1];
        VkShaderModule &module = program.vertexModules[mask & 15];
        if (!module) {
            std::string log;
            module = build(true, program.vertex, mask & 15, log);
            if (!module) fail("GLSL program " + std::to_string(id) + " cannot draw this vertex format: " + log);
        }
        return module;
    }

    VkShaderModule CustomPrograms::fragment(u32 id) {
        std::lock_guard guard(lock);
        if (id == 0 || id > programs.size()) fail("Unknown GLSL program " + std::to_string(id));
        return programs[id - 1].fragmentModule;
    }
} // namespace at
